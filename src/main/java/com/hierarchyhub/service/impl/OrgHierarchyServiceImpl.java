package com.hierarchyhub.service.impl;

import com.hierarchyhub.dto.Constants;
import com.hierarchyhub.config.ExternalServiceProperties;
import com.hierarchyhub.config.OrgHierarchyTransactionConfig;
import com.hierarchyhub.dto.ApiRequest;
import com.hierarchyhub.dto.AssociationRef;
import com.hierarchyhub.dto.BatchLinkExecutionResult;
import com.hierarchyhub.dto.BatchOperationResponse;
import com.hierarchyhub.dto.ChildOrgSummary;
import com.hierarchyhub.dto.CompleteHierarchyRequestParams;
import com.hierarchyhub.dto.HierarchyEvent;
import com.hierarchyhub.dto.HierarchyResponse;
import com.hierarchyhub.dto.LinkOrgRequestBody;
import com.hierarchyhub.dto.OrgHierarchySearchFilter;
import com.hierarchyhub.dto.OrgHierarchySearchRequest;
import com.hierarchyhub.dto.OrgLinkErrorDetail;
import com.hierarchyhub.dto.MoveOrgRequestBody;
import com.hierarchyhub.dto.MoveOrgResponse;
import com.hierarchyhub.dto.OrgCountByLevel;
import com.hierarchyhub.dto.OrgHierarchyInfoRequest;
import com.hierarchyhub.dto.OrgHierarchyInfoResponse;
import com.hierarchyhub.dto.OrgLevelRef;
import com.hierarchyhub.dto.OrgTreeNode;
import com.hierarchyhub.dto.ReadChildrenRequestBody;
import com.hierarchyhub.dto.ReadChildrenResponse;
import com.hierarchyhub.dto.UnlinkOrgRequestBody;
import com.hierarchyhub.dto.UnmappedOrgsFilter;
import com.hierarchyhub.dto.UnmappedOrgsRequest;
import com.hierarchyhub.exception.ErrorCode;
import com.hierarchyhub.exception.ServiceException;
import com.hierarchyhub.model.ApiResponse;
import com.hierarchyhub.model.HierarchyLevelRecord;
import com.hierarchyhub.model.OrganisationRecord;
import com.hierarchyhub.model.OrgHierarchyDto;
import com.hierarchyhub.model.OrgHierarchyDtoWithDepth;
import com.hierarchyhub.model.OrgHierarchySearchDto;
import com.hierarchyhub.model.OrgDataRecord;
import com.hierarchyhub.model.PageWithCount;
import com.hierarchyhub.model.PagedSearchResponse;
import com.hierarchyhub.model.UnmappedOrgDto;
import com.hierarchyhub.repository.OrgHierarchyRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hierarchyhub.service.HierarchyEventPublisher;
import com.hierarchyhub.service.OrgHierarchyLevelService;
import com.hierarchyhub.service.OrgHierarchyService;
import com.hierarchyhub.util.AppUtil;
import com.hierarchyhub.util.AuthUtils;
import org.igot.common.auth.UserDetails;
import com.hierarchyhub.util.CassandraUtils;
import com.hierarchyhub.util.ElasticsearchUtil;
import com.hierarchyhub.util.RedisCache;
import com.hierarchyhub.validation.OrgHierarchyValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

@Service
public class OrgHierarchyServiceImpl implements OrgHierarchyService {

    private static final Logger log = LoggerFactory.getLogger(OrgHierarchyServiceImpl.class);

    private final OrgHierarchyRepository orgHierarchyRepository;
    private final OrgHierarchyValidator orgHierarchyValidator;
    private final AuthUtils authUtils;
    private final CassandraUtils cassandraUtils;
    private final HierarchyEventPublisher hierarchyEventPublisher;
    private final OrgHierarchyLevelService orgHierarchyLevelService;
    private final RedisCache redisCache;
    private final ElasticsearchUtil elasticsearchUtil;
    private final ExternalServiceProperties externalServiceProperties;
    private final int maxDepth;

    @Value("${org-hierarchy.bulk.upload.master-data.cache-ttl-hours}")
    private long masterDataCacheTtlHours;

    @Value("${org-hierarchy.complete.cache-ttl-hours}")
    private long masterHierarchyCacheTtlHours;

    public OrgHierarchyServiceImpl(OrgHierarchyRepository orgHierarchyRepository, OrgHierarchyValidator orgHierarchyValidator,
                                    AuthUtils authUtils, CassandraUtils cassandraUtils, HierarchyEventPublisher hierarchyEventPublisher,
                                    OrgHierarchyLevelService orgHierarchyLevelService, RedisCache redisCache,
                                    ElasticsearchUtil elasticsearchUtil, ExternalServiceProperties externalServiceProperties,
                                    @Value("${org-hierarchy.max-depth}") int maxDepth) {
        this.orgHierarchyRepository = orgHierarchyRepository;
        this.orgHierarchyValidator = orgHierarchyValidator;
        this.authUtils = authUtils;
        this.cassandraUtils = cassandraUtils;
        this.hierarchyEventPublisher = hierarchyEventPublisher;
        this.orgHierarchyLevelService = orgHierarchyLevelService;
        this.redisCache = redisCache;
        this.elasticsearchUtil = elasticsearchUtil;
        this.externalServiceProperties = externalServiceProperties;
        this.maxDepth = maxDepth;
    }

    @Override
    @Transactional(OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER)
    public ApiResponse linkOrgToHierarchy(ApiRequest<LinkOrgRequestBody> request, String accessToken) {
        UserDetails userDetails = authUtils.validateUserAndFetchUserDetails(accessToken);
        orgHierarchyValidator.checkUserRestriction(userDetails);
        String userId = userDetails.getUserId();

        String parentOrgId = request.getRequest().getParentOrgId();
        List<String> childOrganisationIds = extractUniqueChildIdentifiers(request.getRequest().getAssociations());

        if (childOrganisationIds.isEmpty()) {
            log.info("Starting linkOrgToHierarchy (root-init only, no associations): parentOrgId={}", parentOrgId);
            return initializeRootHierarchyOnly(parentOrgId, userId);
        }

        log.info("Starting linkOrgToHierarchy: parentOrgId={}, requestedChildCount={}", parentOrgId, childOrganisationIds.size());

        BatchLinkExecutionResult executionResult = linkChildrenUnderParentBatch(parentOrgId, childOrganisationIds, userId);

        return buildLinkApiResponse(childOrganisationIds.size(),
                executionResult.getSucceededChildOrganisationIds().size(), executionResult.getFailureErrors());
    }

    private ApiResponse initializeRootHierarchyOnly(String parentOrgId, String userId) {
        orgHierarchyRepository.lockRows(Collections.singletonList(parentOrgId));
        validateParentAndCreateHierarchyIfNeeded(parentOrgId, userId);
        return versionedResponse(Constants.API_LINK, new BatchOperationResponse(Constants.MSG_ORG_HIERARCHY_CREATED_WITH_LEVELS));
    }

    @Override
    @Transactional(OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER)
    public BatchLinkExecutionResult linkChildrenUnderParentBatch(String parentOrgId, List<String> childOrganisationIds, String userId) {
        if (CollectionUtils.isEmpty(childOrganisationIds)) {
            return new BatchLinkExecutionResult(Collections.emptyList(), Collections.emptyList());
        }

        TreeSet<String> rowsToLock = sorted(childOrganisationIds);
        rowsToLock.add(parentOrgId);
        orgHierarchyRepository.lockRows(rowsToLock);

        OrganisationRecord parentOrganisationRecord = validateParentAndCreateHierarchyIfNeeded(parentOrgId, userId);
        int parentLevel = Math.max(Constants.ROOT_LEVEL_ZERO, orgHierarchyRepository.chainUp(parentOrgId).size() - 1);
        orgHierarchyValidator.requireChildLevelWithinMax(parentOrgId, parentLevel);

        Map<String, OrganisationRecord> childOrganisationRecords = cassandraUtils.fetchBatchOrganisationsFromTable(childOrganisationIds);
        Map<String, OrgHierarchyDto> existingHierarchyNodes = orgHierarchyRepository.findExisting(childOrganisationIds);
        Set<String> parentAncestorChain = new HashSet<>(orgHierarchyRepository.chainUp(parentOrgId));

        int capacity = childOrganisationIds.size();
        List<String> newChildIdsToInsert = new ArrayList<>(capacity);
        List<String> newChildNamesToInsert = new ArrayList<>(capacity);
        List<String> existingChildIdsToUpdate = new ArrayList<>(capacity);
        List<String> succeededChildOrganisationIds = new ArrayList<>(capacity);
        List<OrgLinkErrorDetail> failureErrors = new ArrayList<>();

        for (String childId : childOrganisationIds) {
            orgHierarchyValidator.validateAndCategorizeChild(childId, parentOrgId, parentOrganisationRecord,
                    childOrganisationRecords.get(childId), existingHierarchyNodes.get(childId), parentAncestorChain,
                    newChildIdsToInsert, newChildNamesToInsert, existingChildIdsToUpdate, succeededChildOrganisationIds, failureErrors);
        }

        // Persist database updates in batch - at most one insert batch, one update batch, one counter update.
        persistBatchChildLinks(parentOrgId, userId, newChildIdsToInsert, newChildNamesToInsert, existingChildIdsToUpdate);

        logBatchLinkSummary(parentOrgId, succeededChildOrganisationIds, failureErrors);

        List<HierarchyEvent> linkEventsToPublish = new ArrayList<>(succeededChildOrganisationIds.size());
        for (String childId : succeededChildOrganisationIds) {
            String childName = childOrganisationRecords.containsKey(childId) ? childOrganisationRecords.get(childId).name() : childId;
            linkEventsToPublish.add(createLinkEvent(childId, parentOrgId, childName, userId));
        }
        publishAfterCommit(() -> hierarchyEventPublisher.publishBatchAsync(linkEventsToPublish));

        if (!succeededChildOrganisationIds.isEmpty()) {
            evictMasterHierarchyCache(parentOrgId);
        }

        return new BatchLinkExecutionResult(succeededChildOrganisationIds, failureErrors);
    }

    private OrganisationRecord validateParentAndCreateHierarchyIfNeeded(String parentId, String userId) {
        OrganisationRecord parentRecord = cassandraUtils.fetchBatchOrganisationsFromTable(Collections.singletonList(parentId)).get(parentId);
        orgHierarchyValidator.requireActiveParentOrganisation(parentId, parentRecord);
        if (!orgHierarchyRepository.findById(parentId).isPresent()) {
            orgHierarchyValidator.requireMinistryOrStateRoot(parentId, parentRecord);
            orgHierarchyRepository.createRoot(parentId, nameOrId(parentRecord), userId);
            orgHierarchyLevelService.ensureDefaultLevelsProvisioned(parentId, userId);
            // A brand-new L0 root never gets a child/move event of its own - without this, its own
            // parentPathId="" / hierarchyLevel=LevelZero would never reach the org-update API at all.
            HierarchyEvent rootCreatedEvent = createLinkEvent(parentId, null, nameOrId(parentRecord), userId);
            publishAfterCommit(() -> hierarchyEventPublisher.publishAsync(rootCreatedEvent));
        } else if (orgHierarchyValidator.isMinistryOrStateRoot(parentRecord)) {
            // safe idempotency: a root created before the levels engine shipped may not have any rows yet
            orgHierarchyLevelService.ensureDefaultLevelsProvisioned(parentId, userId);
        }
        return parentRecord;
    }

    private void persistBatchChildLinks(String parentId, String userId,
                                         List<String> newChildIdsToInsert, List<String> newChildNamesToInsert,
                                         List<String> existingChildIdsToUpdate) {
        if (!CollectionUtils.isEmpty(newChildIdsToInsert)) {
            orgHierarchyRepository.batchInsertMapped(newChildIdsToInsert, newChildNamesToInsert, parentId, userId);
        }
        if (!CollectionUtils.isEmpty(existingChildIdsToUpdate)) {
            orgHierarchyRepository.batchSetParent(existingChildIdsToUpdate, parentId, userId);
        }
        int totalNewlyAttached = newChildIdsToInsert.size() + existingChildIdsToUpdate.size();
        if (totalNewlyAttached > 0) {
            orgHierarchyRepository.incrementChildCountBy(parentId, totalNewlyAttached);
        }
    }

    /** Logs the outcome summary always, plus every individual failure reason (childOrgId/err/errmsg) at WARN when
     *  there are any - otherwise a bulk-link job's per-row validation failures are visible only inside the result
     *  workbook's Error column, never in the application log, making a failed batch impossible to diagnose from
     *  logs alone. */
    private void logBatchLinkSummary(String parentId, List<String> succeededChildIds, List<OrgLinkErrorDetail> failureErrors) {
        log.info("Batch link completed: parentId={}, attachedChildCount={}, succeededChildIds={}, failedCount={}",
                parentId, succeededChildIds.size(), succeededChildIds, failureErrors.size());
        for (OrgLinkErrorDetail failure : failureErrors) {
            log.warn("Batch link failed for childOrgId={} under parentId={}: err={}, errmsg={}",
                    failure.getChildOrgId(), parentId, failure.getErr(), failure.getErrmsg());
        }
    }

    private ApiResponse buildLinkApiResponse(int totalCount, int successCount, List<OrgLinkErrorDetail> failureErrors) {
        if (totalCount == 1 && !CollectionUtils.isEmpty(failureErrors)) {
            OrgLinkErrorDetail failure = failureErrors.get(0);
            return ApiResponse.failure(Constants.API_LINK, HttpStatus.BAD_REQUEST, failure.getErr(), failure.getErrmsg());
        }
        if (successCount == 0 && !CollectionUtils.isEmpty(failureErrors)) {
            ApiResponse response = ApiResponse.failure(Constants.API_LINK, HttpStatus.BAD_REQUEST,
                    ErrorCode.INVALID_REQUEST.name(), Constants.MSG_ALL_ORGS_FAILED_TO_LINK);
            populateLinkResultDetails(response, Constants.MSG_ALL_ORGS_FAILED_TO_LINK, totalCount, 0, failureErrors.size(), failureErrors);
            return response;
        }
        if (!CollectionUtils.isEmpty(failureErrors)) {
            ApiResponse response = versionedResponse(Constants.API_LINK, null);
            response.getParams().setStatus(Constants.STATUS_PARTIAL_SUCCESS);
            response.getParams().setErrmsg(String.format(Constants.MSG_FAILED_TO_LINK_N_OF_TOTAL, failureErrors.size(), totalCount));
            populateLinkResultDetails(response, Constants.MSG_ORG_PARTIALLY_ADDED, totalCount, successCount, failureErrors.size(), failureErrors);
            return response;
        }
        ApiResponse response = versionedResponse(Constants.API_LINK, null);
        populateLinkResultDetails(response, Constants.MSG_ORG_ADDED_TO_HIERARCHY, totalCount, successCount, 0, null);
        return response;
    }

    private void populateLinkResultDetails(ApiResponse response, String message, int totalCount, int successCount,
                                            int failedCount, List<OrgLinkErrorDetail> failureErrors) {
        response.put(Constants.MESSAGE, message);
        response.put(Constants.KEY_TOTAL_COUNT, totalCount);
        response.put(Constants.KEY_SUCCESS_COUNT, successCount);
        response.put(Constants.KEY_FAILED_COUNT, failedCount);
        if (!CollectionUtils.isEmpty(failureErrors)) {
            response.put(Constants.KEY_ERRORS, failureErrors);
        }
    }

    private static List<String> extractUniqueChildIdentifiers(List<AssociationRef> associations) {
        if (CollectionUtils.isEmpty(associations)) {
            return Collections.emptyList();
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (AssociationRef ref : associations) {
            ids.add(ref.getChildOrgId());
        }
        return new ArrayList<>(ids);
    }

    @Override
    @Transactional(OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER)
    public ApiResponse moveOrgInHierarchy(ApiRequest<MoveOrgRequestBody> request, String accessToken) {
        UserDetails userDetails = authUtils.validateUserAndFetchUserDetails(accessToken);
        orgHierarchyValidator.checkUserRestriction(userDetails);
        String userId = userDetails.getUserId();
        String orgId = request.getRequest().getOrgId();
        String newParentId = request.getRequest().getNewParentOrgId();
        log.info("Starting moveOrgInHierarchy: orgId={}, newParentId={}", orgId, newParentId);

        orgHierarchyValidator.validateDistinctEntities(orgId, newParentId);
        Map<String, OrganisationRecord> moveOrganisationRecords = cassandraUtils.fetchBatchOrganisationsFromTable(Arrays.asList(orgId, newParentId));
        orgHierarchyValidator.validateMoveEligibilityInTable(orgId, newParentId, moveOrganisationRecords.get(orgId), moveOrganisationRecords.get(newParentId));

        OrgHierarchyDto existingOrgHierarchyDto = orgHierarchyRepository.findById(orgId).orElseThrow(() -> notFound(orgId));
        if (!orgHierarchyValidator.hasParent(existingOrgHierarchyDto)) {
            throw new ServiceException(ErrorCode.NOT_LINKED, "Org " + orgId + " is unlinked: use /link, not /move");
        }
        String oldParentIdBeforeLock = existingOrgHierarchyDto.parentId();

        orgHierarchyRepository.lockRows(sorted(orgId, oldParentIdBeforeLock, newParentId));

        OrgHierarchyDto lockedOrgHierarchyDto = requireUnchangedParent(orgId, oldParentIdBeforeLock);
        orgHierarchyValidator.requireExisting(orgHierarchyRepository.findById(newParentId).isPresent(),
                String.format(Constants.ERR_NEW_PARENT_NOT_IN_HIERARCHY, newParentId));

        if (orgHierarchyValidator.isAlreadyLinkedTo(lockedOrgHierarchyDto, newParentId)) {
            log.info("moveOrgInHierarchy idempotent no-op: orgId={} is already under newParentId={}", orgId, newParentId);
            MoveOrgResponse noOp = new MoveOrgResponse(orgId, lockedOrgHierarchyDto.parentId(), newParentId, false,
                    Constants.MSG_ALREADY_LINKED_UNDER_PARENT); // idempotent no-op, genuinely distinct from a move
            return versionedResponse(Constants.API_MOVE, noOp);
        }
        List<String> newParentAncestorChain = orgHierarchyRepository.chainUp(newParentId);
        orgHierarchyValidator.validateCyclePrevention(orgId, newParentId, newParentAncestorChain);
        int newParentLevel = Math.max(Constants.ROOT_LEVEL_ZERO, newParentAncestorChain.size() - 1);
        orgHierarchyValidator.requireMoveWithinMaxLevel(orgId, newParentLevel + 1, orgHierarchyRepository.maxDescendantDepth(orgId));

        String oldParentId = lockedOrgHierarchyDto.parentId();
        orgHierarchyRepository.setParent(orgId, newParentId, userId);
        orgHierarchyRepository.decrementChildCount(oldParentId);
        orgHierarchyRepository.incrementChildCount(newParentId);
        log.info("moveOrgInHierarchy completed: orgId={}, oldParentId={}, newParentId={}", orgId, oldParentId, newParentId);

        List<String> movedBranchOrgIds = orgHierarchyRepository.findDescendantSubtreeOrgIds(orgId);
        List<HierarchyEvent> moveEvents = new ArrayList<>(movedBranchOrgIds.size());
        moveEvents.add(createMoveEvent(orgId, newParentId, oldParentId, lockedOrgHierarchyDto.name(), userId));
        for (String descendantId : movedBranchOrgIds) {
            if (!descendantId.equals(orgId)) {
                moveEvents.add(createMoveDescendantResyncEvent(descendantId, userId));
            }
        }
        log.info("moveOrgInHierarchy publishing {} resync event(s) for orgId={} (1 for the moved org + {} descendant(s))",
                moveEvents.size(), orgId, moveEvents.size() - 1);
        publishAfterCommit(() -> hierarchyEventPublisher.publishBatchAsync(moveEvents));
        evictMasterHierarchyCache(orgId); // root is unchanged either way - Move always stays within the same ministry/state

        MoveOrgResponse moved = new MoveOrgResponse(orgId, oldParentId, newParentId, true, Constants.MSG_ORG_MOVED_IN_HIERARCHY);
        return versionedResponse(Constants.API_MOVE, moved);
    }

    @Override
    @Transactional(OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER)
    public ApiResponse unlinkOrgFromHierarchy(ApiRequest<UnlinkOrgRequestBody> request, String accessToken) {
        UserDetails userDetails = authUtils.validateUserAndFetchUserDetails(accessToken);
        orgHierarchyValidator.checkUserRestriction(userDetails);
        String userId = userDetails.getUserId();
        String orgId = request.getRequest().getOrgId();

        // safe default: unlink just orgId (leaf-only) unless the caller explicitly opts into the whole subtree
        Boolean requestedRequireLeaf = request.getRequest().getRequireLeaf();
        boolean requireLeaf = requestedRequireLeaf == null || requestedRequireLeaf;
        log.info("Starting unlinkOrgFromHierarchy: orgId={}, requireLeaf={}", orgId, requireLeaf);

        OrgHierarchyDto existingOrgHierarchyDto = orgHierarchyRepository.findById(orgId).orElseThrow(() -> notFound(orgId));
        if (!orgHierarchyValidator.hasParent(existingOrgHierarchyDto)) {
            throw new ServiceException(ErrorCode.NOT_LINKED, "Org " + orgId + " has no parent");
        }
        String parentIdBeforeLock = existingOrgHierarchyDto.parentId();
        // resolved before detaching - once unlinked, orgId has no parent left to walk up from
        String rootOrgIdBeforeUnlink = findRootOrgId(orgId);

        if (requireLeaf) {
            unlinkSingleLeafOrganisation(orgId, parentIdBeforeLock, userId);
        } else {
            unlinkEntireSubtreeBranch(orgId, parentIdBeforeLock, userId);
        }

        if (rootOrgIdBeforeUnlink != null) {
            publishAfterCommit(() -> redisCache.delete(masterHierarchyCacheKey(rootOrgIdBeforeUnlink)));
        }

        return versionedResponse(Constants.API_UNLINK, new BatchOperationResponse(Constants.MSG_ORG_REMOVED_FROM_HIERARCHY));
    }

    private void unlinkSingleLeafOrganisation(String orgId, String parentIdBeforeLock, String userId) {
        orgHierarchyRepository.lockRows(sorted(orgId, parentIdBeforeLock));
        OrgHierarchyDto lockedOrgHierarchyDto = requireUnchangedParent(orgId, parentIdBeforeLock);

        orgHierarchyValidator.requireNoActiveChildren(orgId, orgHierarchyRepository.hasChildren(orgId));

        orgHierarchyRepository.unlinkRow(orgId, userId);
        orgHierarchyRepository.decrementChildCount(lockedOrgHierarchyDto.parentId());
        log.info("unlinkSingleLeafOrganisation completed: orgId={}, parentId={}", orgId, lockedOrgHierarchyDto.parentId());

        HierarchyEvent unlinkEvent = createUnlinkEvent(orgId, lockedOrgHierarchyDto.parentId(), lockedOrgHierarchyDto.name(), userId);
        publishAfterCommit(() -> hierarchyEventPublisher.publishAsync(unlinkEvent));
    }

    private void unlinkEntireSubtreeBranch(String orgId, String parentIdBeforeLock, String userId) {
        List<String> descendantSubtreeOrgIds = orgHierarchyRepository.findDescendantSubtreeOrgIds(orgId); // unlocked read; re-verified below once locked

        TreeSet<String> rowsToLock = sorted(descendantSubtreeOrgIds);
        rowsToLock.add(parentIdBeforeLock);
        orgHierarchyRepository.lockRows(rowsToLock);
        OrgHierarchyDto lockedOrgHierarchyDto = requireUnchangedParent(orgId, parentIdBeforeLock);

        orgHierarchyRepository.clearSubtree(descendantSubtreeOrgIds, userId);
        orgHierarchyRepository.decrementChildCount(lockedOrgHierarchyDto.parentId());
        log.info("unlinkEntireSubtreeBranch completed: orgId={}, parentId={}, unlinkedSubtreeOrgCount={}",
                orgId, lockedOrgHierarchyDto.parentId(), descendantSubtreeOrgIds.size());

        // Every detached org (orgId and its whole former branch) gets its own event - the branch's own internal
        // parent/child pointers are gone now (all cleared to null in one statement), so each is reported unparented.
        List<HierarchyEvent> subtreeUnlinkEvents = new ArrayList<>(descendantSubtreeOrgIds.size());
        for (String detachedId : descendantSubtreeOrgIds) {
            subtreeUnlinkEvents.add(createUnlinkEvent(detachedId, null, detachedId, userId));
        }
        publishAfterCommit(() -> hierarchyEventPublisher.publishBatchAsync(subtreeUnlinkEvents));
    }

    @Override
    @Transactional(value = OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER, readOnly = true)
    public ApiResponse readOrgChildren(String orgId, ApiRequest<ReadChildrenRequestBody> request, String accessToken) {
        authUtils.validateCallerAuthenticationAndFetchUserId(accessToken);
        OrgHierarchyDto root = orgHierarchyRepository.findById(orgId)
                .orElseThrow(() -> new ServiceException(ErrorCode.ORG_NOT_FOUND, "Org " + orgId + " is not in the hierarchy"));
        ReadChildrenRequestBody body = request == null || request.getRequest() == null
                ? new ReadChildrenRequestBody() : request.getRequest();
        int limit = body.limitOrDefault();
        boolean withDescendantCounts = body.countDescendantsOrDefault();
        boolean levelRequired = body.levelRequiredOrDefault();
        String query = AppUtil.isBlank(body.getQuery()) ? null : body.getQuery().trim();
        String queryPattern = query == null ? null : AppUtil.likeContainsPattern(query);
        // explicit depth always wins; otherwise a search reaches the whole subtree (it has to, to find a match
        // anywhere under orgId), but a plain, filter-less read stays the original "direct children only" default -
        // so a caller who just passes orgId never gets the whole hierarchy back without asking for it.
        int depthLimit = body.getDepth() != null ? Math.min(body.getDepth(), maxDepth) : query != null ? maxDepth : 1;
        // the org's position in the whole hierarchy (an active L0 root, or an unlinked org, is level 0) - not
        // relative to this call's orgId, so calling /read on a deeply-nested org still reports its real, absolute level
        List<String> ancestorChain = orgHierarchyRepository.chainUp(orgId);
        int rootLevel = Math.max(Constants.ROOT_LEVEL_ZERO, ancestorChain.size() - 1);
        Map<Integer, HierarchyLevelRecord> levels = orgHierarchyLevelService.levelMapFor(rootOrgIdOf(ancestorChain));

        List<OrgHierarchyDtoWithDepth> page;
        if (body.getOffset() != null) {
            // offset wins over cursor when both are somehow given - see ReadChildrenRequestBody#offset
            page = orgHierarchyRepository.findDescendantsByOffset(orgId, depthLimit, query, queryPattern, body.getOffset(), limit + 1);
        } else {
            String[] cursor = decodeCursor(body.getCursor());
            page = orgHierarchyRepository.findDescendants(orgId, depthLimit, query, queryPattern,
                    cursor == null ? null : cursor[0], cursor == null ? null : cursor[1], limit + 1);
        }
        boolean hasMore = page.size() > limit;
        List<OrgHierarchyDtoWithDepth> items = hasMore ? page.subList(0, limit) : page;

        List<ChildOrgSummary> summaries = new ArrayList<>();
        for (OrgHierarchyDtoWithDepth item : items) {
            OrgHierarchyDto node = item.node();
            Integer descendantCount = withDescendantCounts ? orgHierarchyRepository.countDescendants(node.id()) : null;
            int childLevel = rootLevel + item.depth();
            summaries.add(new ChildOrgSummary(node.id(), node.name(), node.idle(), node.childCount(), descendantCount,
                    childLevel, orgHierarchyLevelService.levelNameOf(levels, childLevel, node.idle())));
        }
        // a cursor only makes sense when paging by cursor; an offset-paging caller computes its own next offset
        String nextCursor = hasMore && body.getOffset() == null
                ? AppUtil.encodeCursor(lastOf(items).node().name(), lastOf(items).node().id()) : null;
        Integer maxDescendantDepth = levelRequired ? orgHierarchyRepository.maxDescendantDepth(orgId) : null;
        Integer maxCreatedLevel = maxDescendantDepth != null ? rootLevel + maxDescendantDepth : rootLevel;
        ReadChildrenResponse result = new ReadChildrenResponse(root.id(), root.name(), root.idle(), root.childCount(),
                orgHierarchyRepository.countDescendants(orgId), rootLevel,
                orgHierarchyLevelService.levelNameOf(levels, rootLevel, root.idle()), summaries,
                // the blueprint starts at the queried org's own level - e.g. a level-2 org reports L2..L10, never L1
                levelRequired ? orgHierarchyLevelService.levelsBlueprint(levels, rootLevel) : null,
                levelRequired ? maxCreatedLevel : null,
                levelRequired ? Constants.MAX_ALLOWED_LEVEL : null,
                limit, hasMore, nextCursor);
        return versionedResponse(Constants.API_READ, result);
    }

    @Override
    @Transactional(value = OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER, readOnly = true)
    public ApiResponse readOrgHierarchy(String orgId, CompleteHierarchyRequestParams params, String accessToken) {
        authUtils.validateCallerAuthenticationAndFetchUserId(accessToken);

        boolean levelRequired = params.levelRequiredOrDefault();
        Boolean isActiveRoot = orgHierarchyRepository.isActiveRootOrg(orgId);
        orgHierarchyValidator.requireExisting(isActiveRoot != null, "Org " + orgId + " is not in the hierarchy");
        boolean cacheable = params.hasNoDepthFilter() && isActiveRoot;

        if (cacheable) {
            HierarchyResponse cached = redisCache.get(masterHierarchyCacheKey(orgId), new TypeReference<HierarchyResponse>() {
            });
            if (cached != null) {
                return versionedResponse(Constants.API_HIERARCHY, levelRequired ? cached : withoutLevelBlueprint(cached));
            }
        }

        List<OrgHierarchyDto> rows = orgHierarchyRepository.findSubtree(orgId); // already bounded by org-hierarchy.max-depth
        Map<String, OrgHierarchyDto> byId = new LinkedHashMap<>();
        Map<String, List<OrgHierarchyDto>> childrenByParent = new LinkedHashMap<>();
        for (OrgHierarchyDto node : rows) {
            byId.put(node.id(), node);
            if (node.parentId() != null) {
                childrenByParent.computeIfAbsent(node.parentId(), k -> new ArrayList<>()).add(node);
            }
        }
        List<String> ancestorChain = orgHierarchyRepository.chainUp(orgId);
        int rootLevel = Math.max(Constants.ROOT_LEVEL_ZERO, ancestorChain.size() - 1);
        Map<Integer, HierarchyLevelRecord> levels = orgHierarchyLevelService.levelMapFor(rootOrgIdOf(ancestorChain));

        OrgTreeNode tree = buildTree(byId.get(orgId), childrenByParent, params.getDepth(), 1, rootLevel, levels);
        boolean includeLevels = levelRequired || params.hasNoDepthFilter();
        HierarchyResponse result = new HierarchyResponse(tree, countNodes(tree),
                // the blueprint starts at the queried org's own level - e.g. a level-2 org reports L2..L10, never L1
                includeLevels ? orgHierarchyLevelService.levelsBlueprint(levels, rootLevel) : null,
                includeLevels ? orgHierarchyLevelService.maxLevelIn(tree) : null,
                includeLevels ? Constants.MAX_ALLOWED_LEVEL : null);

        if (cacheable) {
            redisCache.setWithTtl(masterHierarchyCacheKey(orgId), result, masterHierarchyCacheTtlHours, TimeUnit.HOURS);
        }
        return versionedResponse(Constants.API_HIERARCHY, levelRequired ? result : withoutLevelBlueprint(result));
    }

    private static HierarchyResponse withoutLevelBlueprint(HierarchyResponse cached) {
        return new HierarchyResponse(cached.getOrg(), cached.getCount(), null, null, null);
    }

    private static String masterHierarchyCacheKey(String orgId) {
        return Constants.MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX + orgId;
    }

    private void evictMasterHierarchyCache(String orgId) {
        String rootOrgId = findRootOrgId(orgId);
        if (rootOrgId != null) {
            publishAfterCommit(() -> redisCache.delete(masterHierarchyCacheKey(rootOrgId)));
        }
    }

    private String findRootOrgId(String orgId) {
        try {
            return orgHierarchyRepository.findRootOrgId(orgId);
        } catch (Exception e) {
            log.warn("Could not resolve root org for master hierarchy cache eviction, orgId={}: {}", orgId, e.getMessage());
            return null;
        }
    }

    @Override
    @Transactional(value = OrgHierarchyTransactionConfig.ORG_HIERARCHY_TX_MANAGER, readOnly = true)
    public ApiResponse readOrgHierarchyInfo(ApiRequest<OrgHierarchyInfoRequest> request, String accessToken) {

        if (!StringUtils.isEmpty(accessToken)) {
            authUtils.validateUserAndFetchUserId(accessToken);
        }
        OrgHierarchyInfoRequest body = request.getRequest();
        String parentOrgId = body.getParentOrgId();
        // childOrgId is optional - a caller that only wants parentOrgId's own counts doesn't need to name one
        String childOrgId = AppUtil.isBlank(body.getChildOrgId()) ? null : body.getChildOrgId();

        if (childOrgId != null && parentOrgId.equals(childOrgId)) {
            throw new ServiceException(ErrorCode.INVALID_REQUEST, "parentOrgId and childOrgId must not be the same");
        }

        List<String> idsToResolve = childOrgId == null ? List.of(parentOrgId) : List.of(parentOrgId, childOrgId);
        Map<String, OrgHierarchyDto> existing = orgHierarchyRepository.findExisting(idsToResolve);
        OrgHierarchyDto parentNode = existing.get(parentOrgId);
        if (parentNode == null) {
            throw notFound(parentOrgId);
        }
        OrgHierarchyDto childNode = null;
        if (childOrgId != null) {
            childNode = existing.get(childOrgId);
            if (childNode == null) {
                throw notFound(childOrgId);
            }
        }

        OrgHierarchyDto targetNode = childNode != null ? childNode : parentNode;
        String targetOrgId = targetNode.id();

        boolean includeAllChildren = body.isIncludeAllChildren();
        // reused below for orgLevel/orgCountByLevel too, when they also target childOrgId - avoids a second chainUp
        List<String> targetAncestorChain = null;
        Boolean isChildOrg = null;
        if (childNode != null) {
            if (includeAllChildren) {
                targetAncestorChain = orgHierarchyRepository.chainUp(childOrgId);
                isChildOrg = targetAncestorChain.contains(parentOrgId);
            } else {
                isChildOrg = parentOrgId.equals(childNode.parentId());
            }
        }

        List<String> ancestorChain = targetAncestorChain != null
                ? targetAncestorChain : orgHierarchyRepository.chainUp(targetOrgId);
        int targetLevel = Math.max(Constants.ROOT_LEVEL_ZERO, ancestorChain.size() - 1);
        Map<Integer, HierarchyLevelRecord> levels = orgHierarchyLevelService.levelMapFor(rootOrgIdOf(ancestorChain));
        String orgLevel = orgHierarchyLevelService.levelNameOf(levels, targetLevel, targetNode.idle());

        List<OrgCountByLevel> orgCountByLevel = body.isIncludeOrgCountByLevel()
                ? orgHierarchyRepository.countDescendantsByLevel(targetOrgId).stream()
                        .map(row -> new OrgCountByLevel(
                                orgHierarchyLevelService.levelNameOf(levels, targetLevel + row.depth(), false),
                                row.count()))
                        .toList()
                : null;

        // orgCount: when both flags are set, derive the total from orgCountByLevel's own rows instead of running
        // a second, near-identical recursive scan of the same subtree
        Integer orgCount;
        if (!includeAllChildren) {
            orgCount = targetNode.childCount();
        } else if (orgCountByLevel != null) {
            orgCount = orgCountByLevel.stream().mapToInt(OrgCountByLevel::getOrgCount).sum();
        } else {
            orgCount = orgHierarchyRepository.countDescendants(targetOrgId);
        }

        // the name of whichever org is "in question" - childOrgId when one is given, else parentOrgId
        String orgName = targetNode.name();

        OrgLevelRef mappedUnderOrg = null;
        if (body.isIncludeMappedUnderOrg()) {
            String immediateParentId = targetNode.parentId();
            mappedUnderOrg = immediateParentId == null ? null
                    : orgHierarchyRepository.findById(immediateParentId)
                            .map(p -> new OrgLevelRef(p.id(), p.name(),
                                    orgHierarchyLevelService.levelNameOf(levels, targetLevel - 1, p.idle())))
                            .orElse(null);
        }

        return versionedResponse(Constants.API_ADMIN_ORG_HIERARCHY_INFO,
                new OrgHierarchyInfoResponse(isChildOrg, orgCount, orgCountByLevel, orgLevel, orgName, mappedUnderOrg));
    }

    @Override
    public List<OrgDataRecord> getMasterData(String rootOrgId) {
        String cacheKey = Constants.ORG_MASTER_DATA_CACHE_KEY_PREFIX + rootOrgId;
        List<Map<String, Object>> cachedRows = redisCache.getList(cacheKey);
        if (cachedRows != null) {
            log.debug("Master-data cache hit for rootOrgId={}", rootOrgId);
            return toMasterDataRecords(cachedRows);
        }

        List<Map<String, Object>> fetchedRows = new ArrayList<>(fetchActiveOrgsUnderRoot(rootOrgId));
        fetchedRows.add(0, rootOrgRow(rootOrgId));
        redisCache.setWithTtl(cacheKey, fetchedRows, masterDataCacheTtlHours, TimeUnit.HOURS);
        return toMasterDataRecords(fetchedRows);
    }

    @Override
    public ApiResponse searchOrgHierarchy(ApiRequest<OrgHierarchySearchRequest> request, String accessToken) {
        authUtils.validateCallerAuthenticationAndFetchUserId(accessToken);
        OrgHierarchySearchRequest body = request.getRequest();
        OrgHierarchySearchFilter filters = Objects.requireNonNullElseGet(body.getFilters(), OrgHierarchySearchFilter::new);
        String parentOrgId = AppUtil.defaultIfBlank(filters.getParentOrgId(), null);
        String excludeOrgWithChildren = AppUtil.defaultIfBlank(filters.getExcludeOrgWithChildren(), null);

        String rootOrgId;
        int rootLevel;
        if (parentOrgId != null) {
            List<String> ancestorChain = chainUpOrNotFound(parentOrgId);
            rootOrgId = rootOrgIdOf(ancestorChain);
            rootLevel = Math.max(Constants.ROOT_LEVEL_ZERO, ancestorChain.size() - 1);
        } else if (excludeOrgWithChildren != null) {
            // the moving org's own root is always an active L0 - no further ancestor lookup needed
            rootOrgId = rootOrgIdOf(chainUpOrNotFound(excludeOrgWithChildren));
            parentOrgId = rootOrgId;
            rootLevel = Constants.ROOT_LEVEL_ZERO;
            log.debug("orgHierarchy search: move-target mode, excludeOrgWithChildren={}, resolved rootOrgId={}", excludeOrgWithChildren, rootOrgId);
        } else {
            throw new ServiceException(ErrorCode.INVALID_REQUEST,
                    "filters.parentOrgId is required when filters.excludeOrgWithChildren is not provided");
        }
        Map<Integer, HierarchyLevelRecord> levels = orgHierarchyLevelService.levelMapFor(rootOrgId);

        Integer level = filters.getLevel();
        Integer depth = level != null ? level - rootLevel : null;
        int depthLimit = depth != null ? Math.max(1, Math.min(depth, maxDepth)) : maxDepth;

        String query = AppUtil.isBlank(body.getQuery()) ? null : body.getQuery().trim();
        String queryPattern = query == null ? null : AppUtil.likeContainsPattern(query);
        int page = AppUtil.pageOrDefault(body.getPage());
        int limit = AppUtil.limitOrDefault(body.getLimit());

        PageWithCount<OrgHierarchyDtoWithDepth> searchPage = orgHierarchyRepository.findDescendantsPageWithCount(
                parentOrgId, depthLimit, query, queryPattern, excludeOrgWithChildren, depth, page * limit, limit);

        List<OrgHierarchySearchDto> items = new ArrayList<>();
        for (OrgHierarchyDtoWithDepth row : searchPage.rows()) {
            OrgHierarchyDto node = row.node();
            int itemLevel = rootLevel + row.depth();
            items.add(new OrgHierarchySearchDto(node.id(), node.name(), itemLevel, orgHierarchyLevelService.levelNameOf(levels, itemLevel, node.idle())));
        }
        log.debug("orgHierarchy search: rootOrgId={}, excludeOrgWithChildren={}, level={}, query={}, page={}, limit={}, totalCount={}, returned={}",
                rootOrgId, excludeOrgWithChildren, level, query, page, limit, searchPage.totalCount(), items.size());
        return versionedResponse(Constants.API_HIERARCHY_LOOKUP, new PagedSearchResponse<>(searchPage.totalCount(), page, limit, items));
    }

    /** {@code chainUp(id)}, refusing with {@code ORG_NOT_FOUND} instead of silently returning an empty chain when {@code id} isn't in the hierarchy at all. */
    private List<String> chainUpOrNotFound(String id) {
        List<String> ancestorChain = orgHierarchyRepository.chainUp(id);
        if (CollectionUtils.isEmpty(ancestorChain)) {
            throw notFound(id);
        }
        return ancestorChain;
    }

    @Override
    public ApiResponse searchUnmappedOrganisations(ApiRequest<UnmappedOrgsRequest> request, String accessToken) {
        authUtils.validateCallerAuthenticationAndFetchUserId(accessToken);
        UnmappedOrgsRequest body = request.getRequest();
        UnmappedOrgsFilter filters = Objects.requireNonNullElseGet(body.getFilters(), UnmappedOrgsFilter::new);
        String query = AppUtil.isBlank(body.getQuery()) ? null : body.getQuery().trim();
        int page = AppUtil.pageOrDefault(body.getPage());
        int limit = AppUtil.limitOrDefault(body.getLimit());

        List<Map<String, Object>> candidates = elasticsearchUtil.scrollSearch(externalServiceProperties.getElasticsearchIndexAlias(),
                unmappedOrgsQuery(filters, query), externalServiceProperties.getElasticsearchScrollPageSize(),
                externalServiceProperties.getElasticsearchScrollKeepAliveMinutes());
        log.debug("unmappedOrgs search: ministryOrStateId={}, ministryOrStateType={}, candidatesFromElasticsearch={}",
                filters.getMinistryOrStateId(), filters.getMinistryOrStateType(), candidates.size());

        Map<String, Map<String, Object>> candidatesById = new LinkedHashMap<>();
        for (Map<String, Object> candidate : candidates) {
            Object id = candidate.get(Constants.ID);
            if (id != null) {
                candidatesById.put(String.valueOf(id), candidate);
            }
        }
        // Phase 2 ACID guard: an Elasticsearch directory hit can still be mid-sync a few seconds after a link, so
        // re-verify against org_hierarchy itself rather than trusting parentPathId being empty/missing in ES alone.
        Set<String> activeMappedIds = orgHierarchyRepository.findActiveMappedIds(candidatesById.keySet());
        if (!activeMappedIds.isEmpty()) {
            log.info("unmappedOrgs search: excluded {} candidate(s) already mapped despite the Elasticsearch directory not reflecting it yet: {}",
                    activeMappedIds.size(), activeMappedIds);
        }

        List<UnmappedOrgDto> unmapped = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : candidatesById.entrySet()) {
            if (!activeMappedIds.contains(entry.getKey())) {
                Map<String, Object> candidate = entry.getValue();
                unmapped.add(new UnmappedOrgDto(entry.getKey(), stringOrNull(candidate.get(Constants.ORG_NAME)),
                        stringOrNull(candidate.get(Constants.MINISTRY_OR_STATE_ID)), stringOrNull(candidate.get(Constants.MINISTRY_OR_STATE_NAME))));
            }
        }
        unmapped.sort(Comparator.comparing(UnmappedOrgDto::name, String.CASE_INSENSITIVE_ORDER).thenComparing(UnmappedOrgDto::id));

        int offset = page * limit;
        List<UnmappedOrgDto> pageItems = offset >= unmapped.size() ? Collections.emptyList()
                : unmapped.subList(offset, Math.min(offset + limit, unmapped.size()));
        log.debug("unmappedOrgs search: unmappedTotal={}, page={}, limit={}, returned={}", unmapped.size(), page, limit, pageItems.size());
        return versionedResponse(Constants.API_HIERARCHY_UNMAPPED_ORGS, new PagedSearchResponse<>(unmapped.size(), page, limit, pageItems));
    }

    private static ObjectNode unmappedOrgsQuery(UnmappedOrgsFilter filters, String query) {
        List<ObjectNode> must = new ArrayList<>();
        if (filters.getStatus() != null) {
            must.add(ElasticsearchUtil.term(Constants.STATUS, filters.getStatus()));
        }
        if (!AppUtil.isBlank(filters.getMinistryOrStateType())) {
            must.add(ElasticsearchUtil.term(Constants.MINISTRY_OR_STATE_TYPE + Constants.RAW_FIELD_SUFFIX, filters.getMinistryOrStateType()));
        }
        if (!AppUtil.isBlank(filters.getMinistryOrStateId())) {
            must.add(ElasticsearchUtil.term(Constants.MINISTRY_OR_STATE_ID + Constants.RAW_FIELD_SUFFIX, filters.getMinistryOrStateId()));
        }
        if (query != null) {
            must.add(ElasticsearchUtil.anyOf(List.of(
                    ElasticsearchUtil.term(Constants.ID + Constants.RAW_FIELD_SUFFIX, query),
                    ElasticsearchUtil.term(Constants.IDENTIFIER + Constants.RAW_FIELD_SUFFIX, query),
                    ElasticsearchUtil.matchPhrasePrefix(Constants.ORG_NAME, query))));
        }

        List<ObjectNode> mustNot = List.of(
                ElasticsearchUtil.boolQuery(
                        List.of(ElasticsearchUtil.exists(Constants.PARENT_PATH_ID_KEY)),
                        List.of(ElasticsearchUtil.term(Constants.PARENT_PATH_ID_KEY + Constants.RAW_FIELD_SUFFIX, Constants.EMPTY_PARENT_PATH))));
        return ElasticsearchUtil.boolQuery(must, mustNot);
    }

    private static String stringOrNull(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private List<Map<String, Object>> fetchActiveOrgsUnderRoot(String rootOrgId) {

        Map<String, Object> termFilters = Map.of(
                Constants.MINISTRY_OR_STATE_ID + Constants.RAW_FIELD_SUFFIX, rootOrgId.toLowerCase(),
                Constants.STATUS, Constants.ACTIVE_STATUS);
        return elasticsearchUtil.scrollSearch(externalServiceProperties.getElasticsearchIndexAlias(), termFilters,
                externalServiceProperties.getElasticsearchScrollPageSize(), externalServiceProperties.getElasticsearchScrollKeepAliveMinutes());
    }

    private Map<String, Object> rootOrgRow(String rootOrgId) {
        OrganisationRecord rootOrganisationRecord = cassandraUtils.fetchBatchOrganisationsFromTable(List.of(rootOrgId)).get(rootOrgId);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(Constants.ID, rootOrgId);
        row.put(Constants.ORG_NAME, rootOrganisationRecord == null ? rootOrgId : nameOrId(rootOrganisationRecord));
        return row;
    }

    private static List<OrgDataRecord> toMasterDataRecords(List<Map<String, Object>> rows) {
        List<OrgDataRecord> records = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Object id = row.get(Constants.ID);
            Object name = row.get(Constants.ORG_NAME);
            if (id != null) {
                records.add(new OrgDataRecord(String.valueOf(id), name == null ? "" : String.valueOf(name)));
            }
        }
        return records;
    }

    private OrgTreeNode buildTree(OrgHierarchyDto node, Map<String, List<OrgHierarchyDto>> childrenByParent, Integer depthLimit,
                                   int currentDepth, int level, Map<Integer, HierarchyLevelRecord> levels) {
        List<OrgTreeNode> associations = new ArrayList<>();
        if (depthLimit == null || currentDepth < depthLimit) {
            for (OrgHierarchyDto child : childrenByParent.getOrDefault(node.id(), Collections.emptyList())) {
                associations.add(buildTree(child, childrenByParent, depthLimit, currentDepth + 1, level + 1, levels));
            }
        }
        return new OrgTreeNode(node.id(), node.name(), node.idle(), node.childCount(), level,
                orgHierarchyLevelService.levelNameOf(levels, level, node.idle()), associations);
    }

    /** {@code rootOrgIdOf(chainUp(orgId))} - {@code chainUp} returns {@code orgId} itself first, the L0 root last. */
    private static String rootOrgIdOf(List<String> ancestorChainSelfFirst) {
        return ancestorChainSelfFirst.get(ancestorChainSelfFirst.size() - 1);
    }

    private static int countNodes(OrgTreeNode node) {
        int count = 1;
        for (OrgTreeNode child : node.getAssociations()) {
            count += countNodes(child);
        }
        return count;
    }

    private static String[] decodeCursor(String cursor) {
        if (AppUtil.isBlank(cursor)) {
            return null;
        }
        try {
            return AppUtil.decodeCursor(cursor);
        } catch (IllegalArgumentException e) {
            throw new ServiceException(ErrorCode.INVALID_REQUEST, "Malformed cursor: " + cursor);
        }
    }

    /** Re-reads {@code id} under the lock and refuses with CONCURRENT_MODIFICATION if its parent moved since the pre-check. */
    private OrgHierarchyDto requireUnchangedParent(String id, String parentIdBeforeLock) {
        OrgHierarchyDto node = orgHierarchyRepository.findById(id).orElseThrow(() -> notFound(id));
        if (!parentIdBeforeLock.equals(node.parentId())) {
            throw new ServiceException(ErrorCode.CONCURRENT_MODIFICATION,
                    "The parent of " + id + " changed while this request was waiting; retry");
        }
        return node;
    }

    private static String nameOrId(OrganisationRecord record) {
        return AppUtil.defaultIfBlank(record.name(), record.id());
    }

    // ================================================================ Kafka event publishing (post-commit only)

    /**
     * Zero-phantom-events rule: {@code publishTask} only ever runs after the enclosing PostgreSQL transaction has
     * actually committed - if it rolls back, nothing is published. Runs immediately when there is no active
     * transaction (e.g. a direct unit-test call), so callers never need their own fallback.
     */
    private void publishAfterCommit(Runnable publishTask) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishTask.run();
                }
            });
        } else {
            publishTask.run();
        }
    }

    private static HierarchyEvent createLinkEvent(String childId, String parentId, String name, String userId) {
        return new HierarchyEvent(childId, parentId, null, name, false, Constants.EVENT_TYPE_LINK, System.currentTimeMillis(), userId);
    }

    private static HierarchyEvent createMoveEvent(String orgId, String newParentId, String oldParentId, String name, String userId) {
        return new HierarchyEvent(orgId, newParentId, oldParentId, name, false, Constants.EVENT_TYPE_MOVE, System.currentTimeMillis(), userId);
    }

    /** A descendant's own parent_id didn't change in a move - this is purely a "your ancestor chain changed, resync yourself" trigger, same spirit as a subtree-unlink's per-descendant event. Name isn't re-fetched here, same tradeoff subtree-unlink already makes. */
    private static HierarchyEvent createMoveDescendantResyncEvent(String orgId, String userId) {
        return new HierarchyEvent(orgId, null, null, orgId, false, Constants.EVENT_TYPE_MOVE, System.currentTimeMillis(), userId);
    }

    private static HierarchyEvent createUnlinkEvent(String orgId, String prevParentId, String name, String userId) {
        return new HierarchyEvent(orgId, null, prevParentId, name, true, Constants.EVENT_TYPE_UNLINK, System.currentTimeMillis(), userId);
    }

    private static TreeSet<String> sorted(String... ids) {
        TreeSet<String> set = new TreeSet<>();
        for (String id : ids) {
            set.add(id);
        }
        return set;
    }

    private static TreeSet<String> sorted(Collection<String> ids) {
        return new TreeSet<>(ids);
    }

    private static OrgHierarchyDtoWithDepth lastOf(List<OrgHierarchyDtoWithDepth> items) {
        return items.get(items.size() - 1);
    }

    private static ServiceException notFound(String id) {
        return new ServiceException(ErrorCode.ORG_NOT_FOUND, "Org not found in hierarchy: " + id);
    }

    private static ApiResponse versionedResponse(String apiId, Object result) {
        return AppUtil.versionedResponse(apiId, result);
    }
}
