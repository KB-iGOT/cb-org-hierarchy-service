package com.hierarchyhub.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.hierarchyhub.config.ExternalServiceProperties;
import com.hierarchyhub.dto.ApiRequest;
import com.hierarchyhub.dto.Constants;
import com.hierarchyhub.dto.CompleteHierarchyRequestParams;
import com.hierarchyhub.dto.HierarchyEvent;
import com.hierarchyhub.dto.HierarchyResponse;
import com.hierarchyhub.dto.LinkOrgRequestBody;
import com.hierarchyhub.dto.MoveOrgRequestBody;
import com.hierarchyhub.dto.OrgCountByLevel;
import com.hierarchyhub.dto.OrgHierarchyInfoRequest;
import com.hierarchyhub.dto.OrgHierarchySearchFilter;
import com.hierarchyhub.dto.OrgHierarchySearchRequest;
import com.hierarchyhub.dto.OrgTreeNode;
import com.hierarchyhub.dto.UnlinkOrgRequestBody;
import com.hierarchyhub.dto.UnmappedOrgsFilter;
import com.hierarchyhub.dto.UnmappedOrgsRequest;
import com.hierarchyhub.exception.ErrorCode;
import com.hierarchyhub.exception.ServiceException;
import com.hierarchyhub.model.ApiResponse;
import com.hierarchyhub.model.HierarchyLevelRecord;
import com.hierarchyhub.model.OrgDepthCount;
import com.hierarchyhub.model.OrgHierarchyDto;
import com.hierarchyhub.model.OrgHierarchyDtoWithDepth;
import com.hierarchyhub.model.OrganisationRecord;
import com.hierarchyhub.model.PageWithCount;
import com.hierarchyhub.repository.OrgHierarchyRepository;
import com.hierarchyhub.service.HierarchyEventPublisher;
import com.hierarchyhub.service.OrgHierarchyLevelService;
import com.hierarchyhub.util.AuthUtils;
import org.igot.common.auth.UserDetails;
import com.hierarchyhub.util.CassandraUtils;
import com.hierarchyhub.util.ElasticsearchUtil;
import com.hierarchyhub.util.RedisCache;
import com.hierarchyhub.validation.OrgHierarchyValidator;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class OrgHierarchyServiceImplTest {

    private final OrgHierarchyRepository orgHierarchyRepository = mock(OrgHierarchyRepository.class);
    private final OrgHierarchyValidator orgHierarchyValidator = mock(OrgHierarchyValidator.class);
    private final AuthUtils authUtils = mock(AuthUtils.class);
    private final CassandraUtils cassandraUtils = mock(CassandraUtils.class);
    private final HierarchyEventPublisher hierarchyEventPublisher = mock(HierarchyEventPublisher.class);
    private final OrgHierarchyLevelService orgHierarchyLevelService = mock(OrgHierarchyLevelService.class);
    private final RedisCache redisCache = mock(RedisCache.class);
    private final ElasticsearchUtil elasticsearchUtil = mock(ElasticsearchUtil.class);
    private final ExternalServiceProperties externalServiceProperties = mock(ExternalServiceProperties.class);
    private final OrgHierarchyServiceImpl service = new OrgHierarchyServiceImpl(orgHierarchyRepository, orgHierarchyValidator,
            authUtils, cassandraUtils, hierarchyEventPublisher, orgHierarchyLevelService, redisCache, elasticsearchUtil,
            externalServiceProperties, 10);

    @BeforeEach
    public void setUp() {
        when(authUtils.validateCallerAuthenticationAndFetchUserId(anyString())).thenReturn("user-1");
        when(authUtils.validateUserAndFetchUserDetails(anyString()))
                .thenReturn(userDetails("user-1", "own-org", "SPV_ADMIN"));
        when(orgHierarchyLevelService.levelMapFor(anyString())).thenReturn(Map.of(1, new HierarchyLevelRecord(1, "Department", "desc")));
        when(orgHierarchyLevelService.levelNameOf(any(), anyInt(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenAnswer(invocation -> "Department");
    }

    // ------------------------------------------------------------------ linkOrgToHierarchy (root-init only)

    @Test
    public void linkOrgToHierarchyWithNoAssociationsPublishesALinkEventForTheNewRootItself() {
        when(cassandraUtils.fetchBatchOrganisationsFromTable(List.of("root-1")))
                .thenReturn(Map.of("root-1", new OrganisationRecord("root-1", "Ministry One", true, "root-1", 16, "Ministry", null)));
        when(orgHierarchyRepository.findById("root-1")).thenReturn(Optional.empty());
        LinkOrgRequestBody body = new LinkOrgRequestBody();
        body.setParentOrgId("root-1");
        body.setAssociations(List.of());
        ApiRequest<LinkOrgRequestBody> request = new ApiRequest<>();
        request.setRequest(body);

        service.linkOrgToHierarchy(request, "token");

        // without this, a brand-new L0 root would never get its own parentPathId="" / hierarchyLevel=LevelZero
        // org-update call - it gets no link/move event of its own otherwise, only its (later) children would.
        ArgumentCaptor<HierarchyEvent> eventCaptor = ArgumentCaptor.forClass(HierarchyEvent.class);
        verify(hierarchyEventPublisher).publishAsync(eventCaptor.capture());
        HierarchyEvent event = eventCaptor.getValue();
        assertEquals("root-1", event.getOrgId());
        assertNull(event.getParentId());
        assertEquals(Constants.EVENT_TYPE_LINK, event.getEventType());
        assertEquals("user-1", event.getUserId());
    }

    @Test
    public void linkOrgToHierarchyRejectsAnOrgScopedUserWhoseOwnOrgIsNotAnActiveL0Root() {
        when(authUtils.validateUserAndFetchUserDetails("token"))
                .thenReturn(userDetails("user-1", "up-district-1", "STATE_ADMIN"));
        doThrow(new ServiceException(ErrorCode.FORBIDDEN, "not a root"))
                .when(orgHierarchyValidator).checkUserRestriction(any());
        LinkOrgRequestBody body = new LinkOrgRequestBody();
        body.setParentOrgId("root-1");
        body.setAssociations(List.of());
        ApiRequest<LinkOrgRequestBody> request = new ApiRequest<>();
        request.setRequest(body);

        assertThrows(ServiceException.class, () -> service.linkOrgToHierarchy(request, "token"));
        verify(hierarchyEventPublisher, never()).publishAsync(any());
    }

    // ------------------------------------------------------------------ moveOrgInHierarchy

    @Test
    public void moveOrgInHierarchyPublishesOneEventPerDescendantInsteadOfRelyingOnTheConsumerToWalkTheSubtree() {
        OrganisationRecord orgRecord = new OrganisationRecord("org-x", "SIFPSA", true, "root-1", 18, "Directorate", "ministry");
        OrganisationRecord newParentRecord = new OrganisationRecord("new-parent", "DG Medical", true, "root-1", 18, "Directorate", "ministry");
        when(cassandraUtils.fetchBatchOrganisationsFromTable(List.of("org-x", "new-parent")))
                .thenReturn(Map.of("org-x", orgRecord, "new-parent", newParentRecord));
        when(orgHierarchyRepository.findById("org-x"))
                .thenReturn(Optional.of(new OrgHierarchyDto("org-x", "SIFPSA", "old-parent", false, 2)));
        when(orgHierarchyRepository.findById("new-parent"))
                .thenReturn(Optional.of(new OrgHierarchyDto("new-parent", "DG Medical", "root-1", false, 1)));
        when(orgHierarchyRepository.chainUp("new-parent")).thenReturn(List.of("new-parent", "root-1"));
        when(orgHierarchyRepository.findDescendantSubtreeOrgIds("org-x")).thenReturn(List.of("org-x", "child-a", "child-b"));
        when(orgHierarchyValidator.hasParent(any())).thenReturn(true); // org-x already has "old-parent" - eligible to move, not a fresh /link case

        MoveOrgRequestBody body = new MoveOrgRequestBody("org-x", "new-parent");
        ApiRequest<MoveOrgRequestBody> request = new ApiRequest<>();
        request.setRequest(body);

        service.moveOrgInHierarchy(request, "token");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<HierarchyEvent>> eventsCaptor = ArgumentCaptor.forClass(List.class);
        verify(hierarchyEventPublisher, never()).publishAsync(any());
        verify(hierarchyEventPublisher).publishBatchAsync(eventsCaptor.capture());
        List<HierarchyEvent> events = eventsCaptor.getValue();
        assertEquals(3, events.size()); // the moved org itself + its 2 descendants - never fans out via an executor inside the consumer

        HierarchyEvent movedOrgEvent = events.get(0);
        assertEquals("org-x", movedOrgEvent.getOrgId());
        assertEquals("new-parent", movedOrgEvent.getParentId());
        assertEquals("old-parent", movedOrgEvent.getPrevParentId());
        assertEquals(Constants.EVENT_TYPE_MOVE, movedOrgEvent.getEventType());

        HierarchyEvent descendantEventA = events.get(1);
        assertEquals("child-a", descendantEventA.getOrgId());
        assertNull(descendantEventA.getParentId());
        assertEquals(Constants.EVENT_TYPE_MOVE, descendantEventA.getEventType());

        HierarchyEvent descendantEventB = events.get(2);
        assertEquals("child-b", descendantEventB.getOrgId());
        assertEquals(Constants.EVENT_TYPE_MOVE, descendantEventB.getEventType());
    }

    @Test
    public void moveOrgInHierarchyChecksTheNewParentLevelPlusTheMovedOrgsOwnSubtreeDepthAgainstTheL10Ceiling() {
        OrganisationRecord orgRecord = new OrganisationRecord("org-x", "SIFPSA", true, "root-1", 18, "Directorate", "ministry");
        OrganisationRecord newParentRecord = new OrganisationRecord("new-parent", "DG Medical", true, "root-1", 18, "Directorate", "ministry");
        when(cassandraUtils.fetchBatchOrganisationsFromTable(List.of("org-x", "new-parent")))
                .thenReturn(Map.of("org-x", orgRecord, "new-parent", newParentRecord));
        when(orgHierarchyRepository.findById("org-x"))
                .thenReturn(Optional.of(new OrgHierarchyDto("org-x", "SIFPSA", "old-parent", false, 2)));
        when(orgHierarchyRepository.findById("new-parent"))
                .thenReturn(Optional.of(new OrgHierarchyDto("new-parent", "DG Medical", "root-1", false, 1)));
        // new-parent is at L2 (chain: new-parent, dept, root-1 -> size 3 -> level 2) - org-x would land at L3
        when(orgHierarchyRepository.chainUp("new-parent")).thenReturn(List.of("new-parent", "dept", "root-1"));
        when(orgHierarchyRepository.maxDescendantDepth("org-x")).thenReturn(4);
        when(orgHierarchyRepository.findDescendantSubtreeOrgIds("org-x")).thenReturn(List.of("org-x"));
        when(orgHierarchyValidator.hasParent(any())).thenReturn(true);

        MoveOrgRequestBody body = new MoveOrgRequestBody("org-x", "new-parent");
        ApiRequest<MoveOrgRequestBody> request = new ApiRequest<>();
        request.setRequest(body);

        service.moveOrgInHierarchy(request, "token");

        verify(orgHierarchyValidator).requireMoveWithinMaxLevel("org-x", 3, 4);
    }

    @Test
    public void moveOrgInHierarchyAbortsWhenTheLevelCeilingCheckRejectsIt() {
        OrganisationRecord orgRecord = new OrganisationRecord("org-x", "SIFPSA", true, "root-1", 18, "Directorate", "ministry");
        OrganisationRecord newParentRecord = new OrganisationRecord("new-parent", "DG Medical", true, "root-1", 18, "Directorate", "ministry");
        when(cassandraUtils.fetchBatchOrganisationsFromTable(List.of("org-x", "new-parent")))
                .thenReturn(Map.of("org-x", orgRecord, "new-parent", newParentRecord));
        when(orgHierarchyRepository.findById("org-x"))
                .thenReturn(Optional.of(new OrgHierarchyDto("org-x", "SIFPSA", "old-parent", false, 2)));
        when(orgHierarchyRepository.findById("new-parent"))
                .thenReturn(Optional.of(new OrgHierarchyDto("new-parent", "DG Medical", "root-1", false, 1)));
        when(orgHierarchyRepository.chainUp("new-parent")).thenReturn(List.of("new-parent", "root-1"));
        when(orgHierarchyValidator.hasParent(any())).thenReturn(true);
        doThrow(new ServiceException(ErrorCode.INVALID_REQUEST, "would exceed L10"))
                .when(orgHierarchyValidator).requireMoveWithinMaxLevel(anyString(), anyInt(), any());

        MoveOrgRequestBody body = new MoveOrgRequestBody("org-x", "new-parent");
        ApiRequest<MoveOrgRequestBody> request = new ApiRequest<>();
        request.setRequest(body);

        assertThrows(ServiceException.class, () -> service.moveOrgInHierarchy(request, "token"));

        verify(orgHierarchyRepository, never()).setParent(anyString(), anyString(), anyString());
    }

    // ------------------------------------------------------------------ searchOrgHierarchy

    @Test
    public void searchOrgHierarchyRejectsWhenNeitherParentOrgIdNorExcludeOrgWithChildrenIsGiven() {
        ApiRequest<OrgHierarchySearchRequest> request = requestWith(new OrgHierarchySearchFilter(), null, null, null);

        assertThrows(ServiceException.class, () -> service.searchOrgHierarchy(request, "token"));
    }

    @Test
    public void searchOrgHierarchyRejectsAnUnknownParentOrgId() {
        when(orgHierarchyRepository.chainUp("missing")).thenReturn(List.of());
        OrgHierarchySearchFilter filters = new OrgHierarchySearchFilter();
        filters.setParentOrgId("missing");
        ApiRequest<OrgHierarchySearchRequest> request = requestWith(filters, null, null, null);

        assertThrows(ServiceException.class, () -> service.searchOrgHierarchy(request, "token"));
    }

    @Test
    public void searchOrgHierarchyGeneralSearchPassesParentOrgIdDirectlyWithNoExclusion() {
        when(orgHierarchyRepository.chainUp("root-1")).thenReturn(List.of("root-1"));
        PageWithCount<OrgHierarchyDtoWithDepth> page = new PageWithCount<>(
                List.of(new OrgHierarchyDtoWithDepth(new OrgHierarchyDto("c1", "Health Dept", "root-1", false, 0), 1)), 142L);
        when(orgHierarchyRepository.findDescendantsPageWithCount(eq("root-1"), eq(10), isNull(), isNull(), isNull(), isNull(), eq(0), eq(50)))
                .thenReturn(page);
        OrgHierarchySearchFilter filters = new OrgHierarchySearchFilter();
        filters.setParentOrgId("root-1");
        ApiRequest<OrgHierarchySearchRequest> request = requestWith(filters, null, null, null);

        ApiResponse response = service.searchOrgHierarchy(request, "token");

        assertEquals(142L, ((Number) response.get("count")).longValue());
        assertEquals(0, response.get("page"));
        assertEquals(50, response.get("limit"));
        List<?> items = (List<?>) response.get("organizations");
        assertEquals(1, items.size());
        Map<?, ?> item = (Map<?, ?>) items.get(0);
        assertEquals("c1", item.get("id"));
        assertEquals(1, item.get("level"));
    }

    @Test
    public void searchOrgHierarchyMoveTargetSearchResolvesParentOrgIdFromExcludeOrgWithChildrenAndPrunesIt() {
        when(orgHierarchyRepository.chainUp("moving-org")).thenReturn(List.of("moving-org", "dept-1", "root-1"));
        PageWithCount<OrgHierarchyDtoWithDepth> page = new PageWithCount<>(List.of(), 0L);
        when(orgHierarchyRepository.findDescendantsPageWithCount(eq("root-1"), eq(10), isNull(), isNull(), eq("moving-org"), isNull(), eq(0), eq(50)))
                .thenReturn(page);
        OrgHierarchySearchFilter filters = new OrgHierarchySearchFilter();
        filters.setExcludeOrgWithChildren("moving-org");
        ApiRequest<OrgHierarchySearchRequest> request = requestWith(filters, null, null, null);

        service.searchOrgHierarchy(request, "token");

        verify(orgHierarchyRepository).findDescendantsPageWithCount(eq("root-1"), eq(10), isNull(), isNull(), eq("moving-org"), isNull(), eq(0), eq(50));
        verify(orgHierarchyRepository, never()).chainUp("root-1"); // the moving org's own chain already told us its root is L0 - no second lookup needed
    }

    @Test
    public void searchOrgHierarchyLevelFilterCapsRecursionDepthAndFiltersToThatLevel() {
        when(orgHierarchyRepository.chainUp("root-1")).thenReturn(List.of("root-1"));
        PageWithCount<OrgHierarchyDtoWithDepth> page = new PageWithCount<>(
                List.of(new OrgHierarchyDtoWithDepth(new OrgHierarchyDto("c1", "Directorate", "p1", false, 0), 2)), 1L);
        when(orgHierarchyRepository.findDescendantsPageWithCount(eq("root-1"), eq(2), isNull(), isNull(), isNull(), eq(2), eq(0), eq(50)))
                .thenReturn(page);
        OrgHierarchySearchFilter filters = new OrgHierarchySearchFilter();
        filters.setParentOrgId("root-1");
        filters.setLevel(2);
        ApiRequest<OrgHierarchySearchRequest> request = requestWith(filters, null, null, null);

        service.searchOrgHierarchy(request, "token");

        // depthLimit passed to the repository is capped to the requested level (2), not the service's full maxDepth (10)
        verify(orgHierarchyRepository).findDescendantsPageWithCount(eq("root-1"), eq(2), isNull(), isNull(), isNull(), eq(2), eq(0), eq(50));
    }

    @Test
    public void searchOrgHierarchyPreservesTheRepositorysLevelByLevelRowOrder() {
        when(orgHierarchyRepository.chainUp("root-1")).thenReturn(List.of("root-1"));
        // the repository (ORDER BY depth, lower(name), id) already returns L1 before L2 even though "Alpha" < "Zeta" alphabetically
        PageWithCount<OrgHierarchyDtoWithDepth> page = new PageWithCount<>(List.of(
                new OrgHierarchyDtoWithDepth(new OrgHierarchyDto("l1", "Zeta Department", "root-1", false, 0), 1),
                new OrgHierarchyDtoWithDepth(new OrgHierarchyDto("l2", "Alpha Directorate", "l1", false, 0), 2)), 2L);
        when(orgHierarchyRepository.findDescendantsPageWithCount(eq("root-1"), eq(10), isNull(), isNull(), isNull(), isNull(), eq(0), eq(50)))
                .thenReturn(page);
        OrgHierarchySearchFilter filters = new OrgHierarchySearchFilter();
        filters.setParentOrgId("root-1");
        ApiRequest<OrgHierarchySearchRequest> request = requestWith(filters, null, null, null);

        ApiResponse response = service.searchOrgHierarchy(request, "token");

        List<?> organizations = (List<?>) response.get("organizations");
        assertEquals("l1", ((Map<?, ?>) organizations.get(0)).get("id"));
        assertEquals("l2", ((Map<?, ?>) organizations.get(1)).get("id"));
    }

    // ------------------------------------------------------------------ searchUnmappedOrganisations

    @Test
    public void searchUnmappedOrganisationsExcludesOrgsTheAcidGuardFindsAlreadyMapped() {
        when(externalServiceProperties.getElasticsearchIndexAlias()).thenReturn("org_alias");
        when(elasticsearchUtil.scrollSearch(eq("org_alias"), any(ObjectNode.class), anyInt(), anyInt())).thenReturn(List.of(
                Map.of("id", "o1", "orgName", "Alpha Org", "ministryOrStateId", "root-1", "ministryOrStateName", "State One"),
                Map.of("id", "o2", "orgName", "Beta Org", "ministryOrStateId", "root-1", "ministryOrStateName", "State One")));
        when(orgHierarchyRepository.findActiveMappedIds(any())).thenReturn(java.util.Set.of("o2"));
        UnmappedOrgsRequest body = new UnmappedOrgsRequest();
        body.setFilters(new UnmappedOrgsFilter());
        ApiRequest<UnmappedOrgsRequest> request = new ApiRequest<>();
        request.setRequest(body);

        ApiResponse response = service.searchUnmappedOrganisations(request, "token");

        assertEquals(1L, ((Number) response.get("count")).longValue());
        List<?> items = (List<?>) response.get("organizations");
        assertEquals(1, items.size());
        Map<?, ?> item = (Map<?, ?>) items.get(0);
        assertEquals("o1", item.get("id"));
        assertEquals("Alpha Org", item.get("name"));
    }

    @Test
    public void searchUnmappedOrganisationsPagesBeyondResultsReturnsEmptyNotAnError() {
        when(externalServiceProperties.getElasticsearchIndexAlias()).thenReturn("org_alias");
        when(elasticsearchUtil.scrollSearch(eq("org_alias"), any(ObjectNode.class), anyInt(), anyInt())).thenReturn(List.of(
                Map.of("id", "o1", "orgName", "Alpha Org")));
        when(orgHierarchyRepository.findActiveMappedIds(any())).thenReturn(java.util.Set.of());
        UnmappedOrgsRequest body = new UnmappedOrgsRequest();
        body.setFilters(new UnmappedOrgsFilter());
        body.setPage(5);
        body.setLimit(10);
        ApiRequest<UnmappedOrgsRequest> request = new ApiRequest<>();
        request.setRequest(body);

        ApiResponse response = service.searchUnmappedOrganisations(request, "token");

        assertEquals(1L, ((Number) response.get("count")).longValue());
        List<?> items = (List<?>) response.get("organizations");
        assertEquals(0, items.size());
    }

    @Test
    public void unmappedOrgsQueryExcludesOnlyPresentAndNonEmptyParentPathIdNotMerelyPresent() {
        when(externalServiceProperties.getElasticsearchIndexAlias()).thenReturn("org_alias");
        when(elasticsearchUtil.scrollSearch(eq("org_alias"), any(ObjectNode.class), anyInt(), anyInt())).thenReturn(List.of());
        when(orgHierarchyRepository.findActiveMappedIds(any())).thenReturn(java.util.Set.of());
        UnmappedOrgsRequest body = new UnmappedOrgsRequest();
        body.setFilters(new UnmappedOrgsFilter());
        ApiRequest<UnmappedOrgsRequest> request = new ApiRequest<>();
        request.setRequest(body);
        ArgumentCaptor<ObjectNode> queryCaptor = ArgumentCaptor.forClass(ObjectNode.class);

        service.searchUnmappedOrganisations(request, "token");

        verify(elasticsearchUtil).scrollSearch(eq("org_alias"), queryCaptor.capture(), anyInt(), anyInt());
        ObjectNode outerMustNotEntry = (ObjectNode) queryCaptor.getValue().path("bool").path("must_not").get(0);
        ObjectNode nestedBool = (ObjectNode) outerMustNotEntry.path("bool");
        assertEquals("parentPathId", nestedBool.path("must").get(0).path("exists").path("field").asText());
        assertEquals("", nestedBool.path("must_not").get(0).path("term").path("parentPathId.raw").asText());
    }

    private static UserDetails userDetails(String userId, String orgId, String... roles) {
        UserDetails userDetails = new UserDetails();
        userDetails.setUserId(userId);
        userDetails.setOrg(orgId);
        userDetails.setUserRoles(List.of(roles));
        return userDetails;
    }

    private static ApiRequest<OrgHierarchySearchRequest> requestWith(OrgHierarchySearchFilter filters, String query, Integer page, Integer limit) {
        OrgHierarchySearchRequest body = new OrgHierarchySearchRequest();
        body.setFilters(filters);
        body.setQuery(query);
        body.setPage(page);
        body.setLimit(limit);
        ApiRequest<OrgHierarchySearchRequest> request = new ApiRequest<>();
        request.setRequest(body);
        return request;
    }

    // ------------------------------------------------------------------ readOrgHierarchyInfo

    @Test
    public void readOrgHierarchyInfoRejectsInvalidOrUnknownOrgIds() {
        // parentOrgId == childOrgId
        ApiRequest<OrgHierarchyInfoRequest> sameId = orgHierarchyInfoRequest("org-a", "org-a", false, false);
        assertEquals(ErrorCode.INVALID_REQUEST,
                assertThrows(ServiceException.class, () -> service.readOrgHierarchyInfo(sameId, "token")).errorCode());

        // missing parentOrgId
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-b"))).thenReturn(
                Map.of("org-b", new OrgHierarchyDto("org-b", "Org B", "org-a", false, 0)));
        ApiRequest<OrgHierarchyInfoRequest> missingParent = orgHierarchyInfoRequest("org-a", "org-b", false, false);
        assertEquals(ErrorCode.ORG_NOT_FOUND,
                assertThrows(ServiceException.class, () -> service.readOrgHierarchyInfo(missingParent, "token")).errorCode());

        // missing childOrgId
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-b"))).thenReturn(
                Map.of("org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 3)));
        ApiRequest<OrgHierarchyInfoRequest> missingChild = orgHierarchyInfoRequest("org-a", "org-b", false, false);
        assertEquals(ErrorCode.ORG_NOT_FOUND,
                assertThrows(ServiceException.class, () -> service.readOrgHierarchyInfo(missingChild, "token")).errorCode());
    }

    @Test
    public void readOrgHierarchyInfoValidatesOnlyWhenAccessTokenIsPresent() {
        when(orgHierarchyRepository.findExisting(List.of("org-a")))
                .thenReturn(Map.of("org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 0)));
        when(orgHierarchyRepository.chainUp("org-a")).thenReturn(List.of("org-a"));
        ApiRequest<OrgHierarchyInfoRequest> req = orgHierarchyInfoRequest("org-a", null, false, false);

        // no accessToken sent - served anyway, validation skipped entirely
        ApiResponse noTokenResponse = service.readOrgHierarchyInfo(req, null);
        assertEquals(0, noTokenResponse.get("orgCount"));
        verify(authUtils, never()).validateUserAndFetchUserId(any());

        // accessToken sent - still validated as usual, via the role-checked authorization method
        service.readOrgHierarchyInfo(req, "token");
        verify(authUtils, times(1)).validateUserAndFetchUserId("token");
    }

    @Test
    public void readOrgHierarchyInfoIsChildOrgComparesDirectParentIdOrWalksChainUpDependingOnIncludeAllChildren() {
        // includeAllChildren=false - isChildOrg is a single direct-parent-id comparison, no chainUp for that check
        // itself; chainUp is still called exactly once, for the now-unconditional orgLevel (targeting childOrgId)
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-b"))).thenReturn(Map.of(
                "org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 3),
                "org-b", new OrgHierarchyDto("org-b", "Org B", "org-a", false, 0)));
        when(orgHierarchyRepository.chainUp("org-b")).thenReturn(List.of("org-b", "org-a"));
        ApiRequest<OrgHierarchyInfoRequest> directChild = orgHierarchyInfoRequest("org-a", "org-b", false, false);
        assertTrue((Boolean) service.readOrgHierarchyInfo(directChild, "token").get("isChildOrg"));
        verify(orgHierarchyRepository, times(1)).chainUp("org-b");

        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-b"))).thenReturn(Map.of(
                "org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 3),
                "org-b", new OrgHierarchyDto("org-b", "Org B", "org-x", false, 0))); // "org-b"'s parent is "org-x", not "org-a"
        ApiRequest<OrgHierarchyInfoRequest> notDirectChild = orgHierarchyInfoRequest("org-a", "org-b", false, false);
        assertFalse((Boolean) service.readOrgHierarchyInfo(notDirectChild, "token").get("isChildOrg"));

        // includeAllChildren=true - walks chainUp instead, true whenever it reaches parentOrgId at any depth; this
        // same chainUp call is reused for orgLevel too (no second query for the same target)
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-c"))).thenReturn(Map.of(
                "org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 1),
                "org-c", new OrgHierarchyDto("org-c", "Org C", "org-b", false, 0)));
        when(orgHierarchyRepository.chainUp("org-c")).thenReturn(List.of("org-c", "org-b", "org-a"));
        ApiRequest<OrgHierarchyInfoRequest> reachesParent = orgHierarchyInfoRequest("org-a", "org-c", true, false);
        assertTrue((Boolean) service.readOrgHierarchyInfo(reachesParent, "token").get("isChildOrg"));
        verify(orgHierarchyRepository, times(1)).chainUp("org-c");

        when(orgHierarchyRepository.chainUp("org-c")).thenReturn(List.of("org-c", "org-z")); // chain never reaches "org-a"
        ApiRequest<OrgHierarchyInfoRequest> neverReachesParent = orgHierarchyInfoRequest("org-a", "org-c", true, false);
        assertFalse((Boolean) service.readOrgHierarchyInfo(neverReachesParent, "token").get("isChildOrg"));
    }

    @Test
    public void readOrgHierarchyInfoOrgCountIsAlwaysPresentAndScopedByIncludeAllChildrenAndTargetsChildOrgIdWhenGiven() {
        // includeAllChildren=false (default) - reuses the already-fetched row field, no extra query, no flag
        // needed; targets childOrgId's own childCount (7), not parentOrgId's (3)
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-b"))).thenReturn(Map.of(
                "org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 3),
                "org-b", new OrgHierarchyDto("org-b", "Org B", "org-a", false, 7)));
        when(orgHierarchyRepository.chainUp("org-b")).thenReturn(List.of("org-b", "org-a"));
        ApiRequest<OrgHierarchyInfoRequest> direct = orgHierarchyInfoRequest("org-a", "org-b", false, false);
        assertEquals(7, service.readOrgHierarchyInfo(direct, "token").get("orgCount"));
        verify(orgHierarchyRepository, never()).countDescendants(anyString());

        // includeAllChildren=true - calls countDescendants against childOrgId ("org-b"), not parentOrgId, since a
        // childOrgId was given; the caller asked about org-b's own subtree, not org-a's
        when(orgHierarchyRepository.countDescendants("org-b")).thenReturn(340);
        ApiRequest<OrgHierarchyInfoRequest> anyDepth = orgHierarchyInfoRequest("org-a", "org-b", true, false);
        assertEquals(340, service.readOrgHierarchyInfo(anyDepth, "token").get("orgCount"));

        // childOrgId omitted entirely - orgCount still works off parentOrgId alone, isChildOrg is left out
        when(orgHierarchyRepository.findExisting(List.of("org-a")))
                .thenReturn(Map.of("org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 7)));
        when(orgHierarchyRepository.chainUp("org-a")).thenReturn(List.of("org-a"));
        ApiRequest<OrgHierarchyInfoRequest> noChildOrgId = orgHierarchyInfoRequest("org-a", null, false, false);
        ApiResponse noChildResponse = service.readOrgHierarchyInfo(noChildOrgId, "token");
        assertEquals(7, noChildResponse.get("orgCount"));
        assertFalse(noChildResponse.containsKey("isChildOrg"));
        verify(orgHierarchyRepository).findExisting(List.of("org-a")); // only parentOrgId resolved - no childOrgId to look up
    }

    @Test
    public void readOrgHierarchyInfoOrgCountByLevelIsOmittedByDefaultResolvesLevelNamesAndFeedsOrgCountWhenBothRequested() {
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-b"))).thenReturn(Map.of(
                "org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 99),
                "org-b", new OrgHierarchyDto("org-b", "Org B", "org-a", false, 12)));
        when(orgHierarchyRepository.chainUp("org-b")).thenReturn(List.of("org-b", "org-a")); // target (childOrgId) is at level 1

        // flag off - orgCount is still there (unconditional), but orgCountByLevel stays absent, no extra query
        ApiRequest<OrgHierarchyInfoRequest> noExtras = orgHierarchyInfoRequest("org-a", "org-b", false, false);
        ApiResponse plainResponse = service.readOrgHierarchyInfo(noExtras, "token");
        assertEquals(12, plainResponse.get("orgCount"));
        assertFalse(plainResponse.containsKey("orgCountByLevel"));
        verify(orgHierarchyRepository, never()).countDescendantsByLevel(anyString());

        // includeOrgCountByLevel=true - targets childOrgId ("org-b"); each row's raw depth is resolved to an
        // absolute level (targetLevel + depth) and then to a display name, never a raw number in the response
        when(orgHierarchyRepository.countDescendantsByLevel("org-b"))
                .thenReturn(List.of(new OrgDepthCount(1, 12), new OrgDepthCount(2, 328)));
        when(orgHierarchyLevelService.levelNameOf(any(), eq(2), eq(false))).thenReturn("Directorate");
        when(orgHierarchyLevelService.levelNameOf(any(), eq(3), eq(false))).thenReturn("Field Unit");
        ApiRequest<OrgHierarchyInfoRequest> withBreakdown = orgHierarchyInfoRequest("org-a", "org-b", false, true);
        ApiResponse response = service.readOrgHierarchyInfo(withBreakdown, "token");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> orgCountByLevel = (List<Map<String, Object>>) response.get("orgCountByLevel");
        assertEquals(2, orgCountByLevel.size());
        assertEquals("Directorate", orgCountByLevel.get(0).get("orgLevel"));
        assertEquals(12, orgCountByLevel.get(0).get("orgCount"));
        assertEquals("Field Unit", orgCountByLevel.get(1).get("orgLevel"));
        assertEquals(328, orgCountByLevel.get(1).get("orgCount"));

        // includeAllChildren + includeOrgCountByLevel together - orgCount is summed from orgCountByLevel's own
        // rows (12 + 328 = 340) instead of a second, near-identical countDescendants scan of the same subtree
        ApiRequest<OrgHierarchyInfoRequest> withBoth = orgHierarchyInfoRequest("org-a", "org-b", true, true);
        assertEquals(340, service.readOrgHierarchyInfo(withBoth, "token").get("orgCount"));
        verify(orgHierarchyRepository, never()).countDescendants(anyString());
    }

    @Test
    public void readOrgHierarchyInfoOrgLevelOrgNameAndMappedUnderOrgTargetChildOrgIdWhenGivenElseParentOrgId() {
        // only parentOrgId, an L0 root - orgLevel/orgName are its own, mappedUnderOrg is null (no parent to point at)
        when(orgHierarchyRepository.findExisting(List.of("org-a")))
                .thenReturn(Map.of("org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 0)));
        when(orgHierarchyRepository.chainUp("org-a")).thenReturn(List.of("org-a")); // L0 root itself
        when(orgHierarchyLevelService.levelNameOf(any(), eq(0), eq(false))).thenReturn(Constants.ROOT_LEVEL_ZERO_NAME);
        ApiRequest<OrgHierarchyInfoRequest> parentOnly = orgHierarchyInfoRequest("org-a", null, false, false, true);
        ApiResponse rootResponse = service.readOrgHierarchyInfo(parentOnly, "token");
        assertEquals(Constants.ROOT_LEVEL_ZERO_NAME, rootResponse.get("orgLevel"));
        assertEquals("Org A", rootResponse.get("orgName"));
        assertFalse(rootResponse.containsKey("mappedUnderOrg"));
        verify(orgHierarchyRepository, never()).findById("org-a"); // org-a has no parent - never looked up

        // both ids given - orgLevel/orgName/mappedUnderOrg all switch to childOrgId's own (deeper) level/parent
        when(orgHierarchyRepository.findExisting(List.of("org-a", "org-d"))).thenReturn(Map.of(
                "org-a", new OrgHierarchyDto("org-a", "Org A", null, false, 0),
                "org-d", new OrgHierarchyDto("org-d", "Org D", "org-c", false, 0)));
        when(orgHierarchyRepository.chainUp("org-d")).thenReturn(List.of("org-d", "org-c", "org-b", "org-a"));
        when(orgHierarchyLevelService.levelNameOf(any(), eq(3), eq(false))).thenReturn("L3");
        when(orgHierarchyLevelService.levelNameOf(any(), eq(2), eq(false))).thenReturn("L2");
        when(orgHierarchyRepository.findById("org-c")).thenReturn(Optional.of(new OrgHierarchyDto("org-c", "Org C", "org-b", false, 1)));
        ApiRequest<OrgHierarchyInfoRequest> withChild = orgHierarchyInfoRequest("org-a", "org-d", false, false, true);
        ApiResponse childResponse = service.readOrgHierarchyInfo(withChild, "token");
        assertEquals("L3", childResponse.get("orgLevel"));
        assertEquals("Org D", childResponse.get("orgName")); // childOrgId given - orgName now echoes its own name too
        @SuppressWarnings("unchecked")
        Map<String, Object> mappedUnderOrg = (Map<String, Object>) childResponse.get("mappedUnderOrg");
        assertEquals("org-c", mappedUnderOrg.get("id")); // org-d's own immediate parent - not request's parentOrgId ("org-a")
        assertEquals("Org C", mappedUnderOrg.get("name"));
        assertEquals("L2", mappedUnderOrg.get("orgLevel")); // one level up from org-d's own "L3"

        // level 3 has no name stored for this root - left out of the response, not fabricated
        when(orgHierarchyLevelService.levelNameOf(any(), eq(3), eq(false))).thenReturn(null);
        assertFalse(service.readOrgHierarchyInfo(withChild, "token").containsKey("orgLevel"));
    }

    private static CompleteHierarchyRequestParams completeHierarchyParams(Integer depth, boolean levelRequired) {
        CompleteHierarchyRequestParams params = new CompleteHierarchyRequestParams();
        params.setDepth(depth);
        params.setLevelRequired(levelRequired);
        return params;
    }

    // ------------------------------------------------------------------ readOrgChildren (/read)

    @Test
    public void readOrgChildrenAlwaysReportsTheRootsTotalChildCountRegardlessOfTheCountDescendantsFlag() {
        when(orgHierarchyRepository.findById("org-a")).thenReturn(Optional.of(
                new OrgHierarchyDto("org-a", "Org A", null, false, 3)));
        when(orgHierarchyRepository.chainUp("org-a")).thenReturn(List.of("org-a"));
        when(orgHierarchyRepository.findDescendants(eq("org-a"), eq(1), isNull(), isNull(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of());
        when(orgHierarchyRepository.countDescendants("org-a")).thenReturn(47);

        ApiResponse response = service.readOrgChildren("org-a", null, "token");

        assertEquals(47, response.get("totalChildCount"));
    }

    // ------------------------------------------------------------------ readOrgHierarchy (/complete caching)

    @Test
    public void readOrgHierarchyCacheHitWithLevelRequiredReturnsCachedResponseDirectlyNeverTouchingTheDatabase() {
        when(orgHierarchyRepository.isActiveRootOrg("org-a")).thenReturn(true);
        OrgTreeNode cachedTree = new OrgTreeNode("org-a", "Org A", false, 0, 0, "L0", null);
        HierarchyResponse cached = new HierarchyResponse(cachedTree, 1, List.of(), 0, 10);
        when(redisCache.get(eq(Constants.MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX + "org-a"), any(TypeReference.class)))
                .thenReturn(cached);

        ApiResponse response = service.readOrgHierarchy("org-a", completeHierarchyParams(null, true), "token");

        assertEquals("org-a", response.get("id"));
        assertEquals(1, response.get("count"));
        verify(orgHierarchyRepository, never()).findSubtree(anyString());
    }

    @Test
    public void readOrgHierarchyCacheHitWithoutLevelRequiredStripsTheBlueprintFromTheCachedResponse() {
        when(orgHierarchyRepository.isActiveRootOrg("org-a")).thenReturn(true);
        OrgTreeNode cachedTree = new OrgTreeNode("org-a", "Org A", false, 0, 0, "L0", null);
        HierarchyResponse cached = new HierarchyResponse(cachedTree, 1, List.of(), 0, 10);
        when(redisCache.get(eq(Constants.MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX + "org-a"), any(TypeReference.class)))
                .thenReturn(cached);

        ApiResponse response = service.readOrgHierarchy("org-a", completeHierarchyParams(null, false), "token");

        assertEquals("org-a", response.get("id"));
        assertNull(response.get("levels"));
        assertNull(response.get("maxCreatedLevel"));
        assertNull(response.get("maxAllowedLevel"));
    }

    @Test
    public void readOrgHierarchyForANonRootOrgNeverConsultsOrWritesTheCacheEvenWithoutADepthFilter() {
        when(orgHierarchyRepository.isActiveRootOrg("org-child")).thenReturn(false);
        when(orgHierarchyRepository.findSubtree("org-child")).thenReturn(List.of(
                new OrgHierarchyDto("org-child", "Org Child", "org-a", false, 0)));
        when(orgHierarchyRepository.chainUp("org-child")).thenReturn(List.of("org-child", "org-a"));

        ApiResponse response = service.readOrgHierarchy("org-child", completeHierarchyParams(null, true), "token");

        assertEquals("org-child", response.get("id"));
        verify(redisCache, never()).get(anyString(), any(TypeReference.class));
        verify(redisCache, never()).setWithTtl(anyString(), any(), anyLong(), any());
        verify(orgHierarchyRepository).findSubtree("org-child");
    }

    @Test
    public void readOrgHierarchyForAnIdleUnlinkedOrgNeverConsultsOrWritesTheCacheEvenThoughParentIdIsAlsoNull() {
        // an unlinked org has parentId == null too - same as a true L0 root - but idle=true means it's detached,
        // not a real root; isActiveRootOrg (parent_id IS NULL AND NOT idle) reports that as false, not cacheable
        when(orgHierarchyRepository.isActiveRootOrg("org-unlinked")).thenReturn(false);
        when(orgHierarchyRepository.findSubtree("org-unlinked")).thenReturn(List.of(
                new OrgHierarchyDto("org-unlinked", "Org Unlinked", null, true, 0)));
        when(orgHierarchyRepository.chainUp("org-unlinked")).thenReturn(List.of("org-unlinked"));

        ApiResponse response = service.readOrgHierarchy("org-unlinked", completeHierarchyParams(null, true), "token");

        assertEquals("org-unlinked", response.get("id"));
        verify(redisCache, never()).get(anyString(), any(TypeReference.class));
        verify(redisCache, never()).setWithTtl(anyString(), any(), anyLong(), any());
        verify(orgHierarchyRepository).findSubtree("org-unlinked");
    }

    @Test
    public void readOrgHierarchyCacheMissButCacheableComputesFromDbAndWritesTheCache() {
        when(redisCache.get(eq(Constants.MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX + "org-a"), any(TypeReference.class)))
                .thenReturn(null);
        when(orgHierarchyRepository.isActiveRootOrg("org-a")).thenReturn(true);
        when(orgHierarchyRepository.findSubtree("org-a")).thenReturn(List.of(
                new OrgHierarchyDto("org-a", "Org A", null, false, 0)));
        when(orgHierarchyRepository.chainUp("org-a")).thenReturn(List.of("org-a"));
        ReflectionTestUtils.setField(service, "masterHierarchyCacheTtlHours", 4L);

        ApiResponse response = service.readOrgHierarchy("org-a", completeHierarchyParams(null, false), "token");

        assertEquals("org-a", response.get("id"));
        assertNull(response.get("levels")); // this caller asked levelRequired=false
        ArgumentCaptor<HierarchyResponse> cachedCaptor = ArgumentCaptor.forClass(HierarchyResponse.class);
        verify(redisCache).setWithTtl(eq(Constants.MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX + "org-a"),
                cachedCaptor.capture(), eq(4L), eq(TimeUnit.HOURS));
        // the cached copy always carries the full blueprint, regardless of what this one caller asked for
        assertEquals(List.of(), cachedCaptor.getValue().getLevels());
    }

    @Test
    public void readOrgHierarchyWithADepthFilterNeverConsultsTheCacheEitherWay() {
        when(orgHierarchyRepository.isActiveRootOrg("org-a")).thenReturn(true);
        when(orgHierarchyRepository.findSubtree("org-a")).thenReturn(List.of(
                new OrgHierarchyDto("org-a", "Org A", null, false, 0)));
        when(orgHierarchyRepository.chainUp("org-a")).thenReturn(List.of("org-a"));

        service.readOrgHierarchy("org-a", completeHierarchyParams(1, true), "token");

        verify(redisCache, never()).get(anyString(), any(TypeReference.class));
        verify(redisCache, never()).setWithTtl(anyString(), any(), anyLong(), any());
    }

    // ------------------------------------------------------------------ master hierarchy cache eviction

    @Test
    public void linkChildrenUnderParentBatchEvictsTheParentsRootCacheOnlyWhenSomethingActuallySucceeded() {
        when(cassandraUtils.fetchBatchOrganisationsFromTable(any())).thenReturn(Map.of());
        when(orgHierarchyRepository.findById("root-1")).thenReturn(Optional.of(
                new OrgHierarchyDto("root-1", "Root", null, false, 0)));
        when(orgHierarchyRepository.findRootOrgId("root-1")).thenReturn("root-1");

        service.linkChildrenUnderParentBatch("root-1", List.of(), "user-1");

        verify(redisCache, never()).delete(anyString());
    }

    @Test
    public void linkChildrenUnderParentBatchChecksTheParentsLevelAgainstTheL10CeilingBeforePersisting() {
        when(cassandraUtils.fetchBatchOrganisationsFromTable(any())).thenReturn(Map.of());
        when(orgHierarchyRepository.findById("root-1")).thenReturn(Optional.of(
                new OrgHierarchyDto("root-1", "Root", null, false, 0)));
        // root-1 is a dept 9 levels deep (chain size 10 -> level 9) - a new child would land at L10, still allowed
        when(orgHierarchyRepository.chainUp("root-1")).thenReturn(
                List.of("root-1", "l8", "l7", "l6", "l5", "l4", "l3", "l2", "l1", "ministry"));

        service.linkChildrenUnderParentBatch("root-1", List.of("child-1"), "user-1");

        verify(orgHierarchyValidator).requireChildLevelWithinMax("root-1", 9);
    }

    @Test
    public void linkChildrenUnderParentBatchAbortsWhenTheLevelCeilingCheckRejectsIt() {
        when(cassandraUtils.fetchBatchOrganisationsFromTable(any())).thenReturn(Map.of());
        when(orgHierarchyRepository.findById("root-1")).thenReturn(Optional.of(
                new OrgHierarchyDto("root-1", "Root", null, false, 0)));
        when(orgHierarchyRepository.chainUp("root-1")).thenReturn(List.of("root-1"));
        doThrow(new ServiceException(ErrorCode.INVALID_REQUEST, "would exceed L10"))
                .when(orgHierarchyValidator).requireChildLevelWithinMax(anyString(), anyInt());

        assertThrows(ServiceException.class, () -> service.linkChildrenUnderParentBatch("root-1", List.of("child-1"), "user-1"));

        verify(orgHierarchyRepository, never()).batchInsertMapped(any(), any(), anyString(), anyString());
    }

    @Test
    public void unlinkOrgFromHierarchyEvictsTheOriginalRootsCacheResolvedBeforeDetaching() {
        when(orgHierarchyRepository.findById("org-x")).thenReturn(Optional.of(
                new OrgHierarchyDto("org-x", "Org X", "parent-1", false, 0)));
        when(orgHierarchyValidator.hasParent(any())).thenReturn(true);
        when(orgHierarchyRepository.findRootOrgId("org-x")).thenReturn("root-1");
        when(orgHierarchyRepository.hasChildren("org-x")).thenReturn(false);

        UnlinkOrgRequestBody body = new UnlinkOrgRequestBody("org-x", true);
        ApiRequest<UnlinkOrgRequestBody> request = new ApiRequest<>();
        request.setRequest(body);

        service.unlinkOrgFromHierarchy(request, "token");

        verify(redisCache).delete(Constants.MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX + "root-1");
    }

    private static ApiRequest<OrgHierarchyInfoRequest> orgHierarchyInfoRequest(String parentOrgId, String childOrgId,
            boolean includeAllChildren, boolean includeOrgCountByLevel) {
        return orgHierarchyInfoRequest(parentOrgId, childOrgId, includeAllChildren, includeOrgCountByLevel, false);
    }

    private static ApiRequest<OrgHierarchyInfoRequest> orgHierarchyInfoRequest(String parentOrgId, String childOrgId,
            boolean includeAllChildren, boolean includeOrgCountByLevel, boolean includeMappedUnderOrg) {
        OrgHierarchyInfoRequest body = new OrgHierarchyInfoRequest();
        body.setParentOrgId(parentOrgId);
        body.setChildOrgId(childOrgId);
        body.setIncludeAllChildren(includeAllChildren);
        body.setIncludeOrgCountByLevel(includeOrgCountByLevel);
        body.setIncludeMappedUnderOrg(includeMappedUnderOrg);
        ApiRequest<OrgHierarchyInfoRequest> request = new ApiRequest<>();
        request.setRequest(body);
        return request;
    }
}
