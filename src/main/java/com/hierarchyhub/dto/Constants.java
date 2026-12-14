package com.hierarchyhub.dto;

import com.hierarchyhub.model.HierarchyLevelRecord;

import java.util.List;

public class Constants {
    public static final String CHILDREN = "children";
    public static final String PARENT_OF = "parent_of";
    public static final String PARENT = "parent";
    public static final String ADDITIONAL_PROPERTIES_DOT = "additionalProperties.";
    public static final String ADDITIONAL_PROPERTIES = "additionalProperties";
    public static final String ID = "id";
    public static final String PARENT_ORG_ID   = "parentOrgId";
    public static final String ROOT_ORG_ID     = "rootOrgId";
    public static final String ORGANIZATIONS   = "organizations";
    public static final String FAILED = "Failed";
    public static final String MESSAGE = "message";
    public static final String RESPONSE = "response";
    public static final String SUCCESS = "success";

    // org-hierarchy v2 (link/move/unlink/read/hierarchy) response envelope api ids
    public static final String API_LINK = "api.org.hierarchy.link";
    public static final String API_MOVE = "api.org.hierarchy.move";
    public static final String API_UNLINK = "api.org.hierarchy.unlink";
    public static final String API_READ = "api.org.hierarchy.read";
    public static final String API_HIERARCHY = "api.org.hierarchy";
    public static final String API_BULK_LINK = "api.org.hierarchy.bulk.link";

    // /bulk/link sheet: a fixed sheet name, matched case-insensitively
    public static final String BULK_LINK_SHEET_NAME = "referenceSheet";

    public static final String BULK_LINK_PARENT_ORGANIZATION_COLUMN = "parentOrganization";
    public static final String BULK_LINK_CHILD_ORGANIZATION_COLUMN = "childOrganization";

    // response envelope status used by the ApiResponse.success/failure factories (uppercase, distinct from the
    // pre-existing lowercase SUCCESS/FAILED above so no existing caller's behaviour changes)
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    // the caller's signed access token, verified in-service rather than trusted from an upstream-resolved header
    public static final String AUTH_TOKEN_HEADER = "x-authenticated-user-token";

    // one consistent message per outcome, instead of a different phrasing per code path that reaches the same outcome
    public static final String MSG_ORG_ADDED_TO_HIERARCHY = "Successfully added organisation to the hierarchy";
    public static final String MSG_ORG_REMOVED_FROM_HIERARCHY = "Successfully removed organisation from the hierarchy";
    public static final String MSG_ORG_MOVED_IN_HIERARCHY = "Successfully moved organisation to the hierarchy";

    // Cassandra organisation master (sunbird.organisation): keyspace/table and column names, named after the actual
    // column value, not a semantic alias - e.g. ORGNAME = "orgname", not NAME_COLUMN = "orgname"
    public static final String CASSANDRA_KEYSPACE = "sunbird";
    public static final String CASSANDRA_ORGANISATION_TABLE = "organisation";
    public static final String ORGNAME = "orgname";
    public static final String STATUS = "status";
    public static final String MINISTRYORSTATEID = "ministryorstateid";
    public static final String ORGANISATIONTYPE = "organisationtype";
    public static final String MINISTRYORSTATETYPE = "ministryorstatetype";
    public static final int ACTIVE_STATUS = 1;

    // the two hierarchy-type values a ministryOrStateType/hierarchyTypeOf ever returns
    public static final String HIERARCHY_TYPE_MINISTRY = "ministry";
    public static final String HIERARCHY_TYPE_STATE = "state";

    public static final String ORG_HIERARCHY_TABLE = "org_hierarchy";
    public static final String ORG_HIERARCHY_LEVEL_TABLE = "org_hierarchy_level";

    public static final String NAME = "name";
    public static final String PARENT_ID = "parent_id";
    public static final String IDLE = "idle";
    public static final String CHILD_COUNT = "child_count";
    public static final String DEPTH = "depth";

    // named-parameter key for the acting user on every org_hierarchy/org_hierarchy_level audit write
    // (created_by/updated_by), shared by OrgHierarchyRepository and OrgHierarchyLevelRepository
    public static final String PARAM_UPDATED_BY = "by";

    // org-hierarchy.ministry.missing policy values
    public static final String MINISTRY_MISSING_POLICY_ALLOW = "ALLOW";

    // POST /link: batch response envelope status/keys and per-rule rejection message templates (see
    // docs/link-api-optimization-and-spec.md for the full guard matrix each of these corresponds to)
    public static final String STATUS_PARTIAL_SUCCESS = "PARTIAL_SUCCESS";
    public static final String KEY_TOTAL_COUNT = "totalCount";
    public static final String KEY_SUCCESS_COUNT = "successCount";
    public static final String KEY_FAILED_COUNT = "failedCount";
    public static final String KEY_ERRORS = "errors";
    public static final String MSG_ORG_PARTIALLY_ADDED = "Partially added organisations to the hierarchy";
    public static final String MSG_ALL_ORGS_FAILED_TO_LINK = "Failed to add organisations to the hierarchy";
    public static final String MSG_FAILED_TO_LINK_N_OF_TOTAL = "Failed to link %d of %d organisations";

    // POST /link with parentOrgId only (no associations): root-initialization-only response - one message either
    // way (new root or already existed), since ensureDefaultLevelsProvisioned is idempotent in both cases
    public static final String MSG_ORG_HIERARCHY_CREATED_WITH_LEVELS = "Organisation hierarchy was created with levels";

    public static final String ERR_CANNOT_BE_OWN_PARENT = "An org cannot be its own parent";
    public static final String ERR_ORG_NOT_FOUND_IN_TABLE = "Org %s not found in organisation table";
    public static final String ERR_ORG_IS_INACTIVE = "Org %s is inactive";
    public static final String ERR_ORG_IS_ROOT_L0 = "Org %s is a %s (organizationType %d): it cannot be attached under another org";
    public static final String ERR_HIERARCHY_TYPE_MISMATCH = "Org %s belongs to the %s hierarchy but parent %s belongs to the %s hierarchy";
    public static final String ERR_DYNAMIC_MINISTRY_MISMATCH = "Org %s belongs to %s %s but parent %s belongs to %s %s";
    public static final String ERR_ALREADY_HAS_PARENT = "Org %s is already under %s; use /move";
    public static final String ERR_CYCLE_DETECTED = "Org %s cannot be placed under %s: that is one of its own descendants";

    public static final String ERR_PARENT_NOT_FOUND_IN_TABLE = "Parent %s not found in organisation table";
    public static final String ERR_PARENT_IS_INACTIVE = "Parent %s is inactive";
    public static final String ERR_PARENT_NOT_MINISTRY_OR_STATE = "Parent organisation %s is not mapped in the hierarchy. Please add it under its correct parent";

    // POST /unlink
    public static final String ERR_ORGANISATION_HAS_CHILDREN = "Organisation %s has active child organisations in the "
            + "hierarchy. Pass 'requireLeaf: false' to unlink the organisation along with its entire subtree.";

    // POST /move
    public static final String ERR_NEW_PARENT_NOT_IN_HIERARCHY = "Parent %s is not in the hierarchy";
    public static final String MSG_ALREADY_LINKED_UNDER_PARENT = "Organisation is already linked under this parent";

    // Kafka hierarchy-mutation event streaming (org-hierarchy-edges topic): event types and system-actor labels
    public static final String EVENT_TYPE_LINK = "LINK";
    public static final String EVENT_TYPE_MOVE = "MOVE";
    public static final String EVENT_TYPE_UNLINK = "UNLINK";
    public static final String SYSTEM_USER = "system";
    public static final String PROJECTION_FAILED_PREFIX = "PROJECTION_FAILED: ";

    // parentPathId: the materialized ancestor breadcrumb synced to Cassandra/Elasticsearch after every mutation
    public static final String PATH_SEPARATOR = "_";
    public static final String EMPTY_PARENT_PATH = "";
    public static final String PARENTPATHID = "parentpathid";

    // admin parent-path repair/sync APIs
    public static final String API_ADMIN_PARENT_PATH = "api.org.hierarchy.admin.parentpath";
    public static final String API_ADMIN_PARENT_PATH_SYNC = "api.org.hierarchy.admin.parentpath.sync";

    // bounded executor bean names
    public static final String PARENT_PATH_EXECUTOR = "parentPathExecutor";
    public static final String BULK_UPLOAD_KAFKA_LISTENER_FACTORY = "bulkUploadListenerContainerFactory";

    // org_hierarchy_level: hierarchy level customization/retrieval (PATCH & GET /org/v2/hierarchy/levels/{rootOrgId})
    public static final String API_LEVELS_UPDATE = "api.org.hierarchy.levels.update";
    public static final String API_LEVELS_READ = "api.org.hierarchy.levels.read";
    public static final String MSG_LEVELS_UPDATED = "Successfully updated hierarchy level definitions";
    // a fixed business rule (also enforced by org_hierarchy_level's own CHECK constraint), never an environment setting
    public static final int MAX_ALLOWED_LEVEL = 10;

    // Caps a single /link call's associations list to the same size bulk-link already chunks its own rows at
    // (org-hierarchy.cassandra.fetch-chunk-size) - a larger batch belongs in bulk-link, not one synchronous call.
    public static final int MAX_LINK_ASSOCIATIONS_PER_REQUEST = 500;
    public static final int ROOT_LEVEL_ZERO = 0;
    public static final String ROOT_LEVEL_ZERO_NAME = "L0";


    public static final List<HierarchyLevelRecord> DEFAULT_LEVELS = List.of(
            new HierarchyLevelRecord(1, "L1", "LevelOne"),
            new HierarchyLevelRecord(2, "L2", "LevelTwo"),
            new HierarchyLevelRecord(3, "L3", "LevelThree"),
            new HierarchyLevelRecord(4, "L4", "LevelFour"),
            new HierarchyLevelRecord(5, "L5", "LevelFive"),
            new HierarchyLevelRecord(6, "L6", "LevelSix"),
            new HierarchyLevelRecord(7, "L7", "LevelSeven"),
            new HierarchyLevelRecord(8, "L8", "LevelEight"),
            new HierarchyLevelRecord(9, "L9", "LevelNine"),
            new HierarchyLevelRecord(10, "L10", "LevelTen"));

    // Sunbird org-update API request body field names
    public static final String ORGANIZATION_ID = "orgId";
    public static final String PARENT_PATH_ID_KEY = "parentPathId";

    // lms-service org-update API ("PATCH /private/v1/org/update") - wrapped in the REQUEST envelope, see OrgUpdateServiceImpl
    public static final String REQUEST = "request";
    public static final String ORGANISATION_ID = "organisationId";
    public static final String HIERARCHY_LEVEL = "hierarchyLevel";
    public static final String UPDATED_BY = "updatedBy";

    public static final List<String> HIERARCHY_LEVEL_NAMES = List.of(
            "LevelZero", "LevelOne", "LevelTwo", "LevelThree", "LevelFour", "LevelFive",
            "LevelSix", "LevelSeven", "LevelEight", "LevelNine", "LevelTen");

    // generic search & pagination - reusable by any paginated endpoint, not just search/unmapped-orgs
    public static final String API_HIERARCHY_LOOKUP = "api.org.hierarchy.lookup";
    public static final String API_HIERARCHY_UNMAPPED_ORGS = "api.org.hierarchy.unmapped.orgs";
    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 200;
    public static final String TOTAL_COUNT = "total_count";

    // SQL named-parameter keys for OrgHierarchyRepository#findDescendantsPageWithCount - generic enough to be
    // reused by any future descendants/search query that needs the same bind parameters
    public static final String DEPTH_LIMIT = "depthLimit";
    public static final String QUERY_EXACT = "queryExact";
    public static final String QUERY_PATTERN = "queryPattern";
    public static final String OFFSET = "offset";
    public static final String LIMIT = "limit";
    public static final String EXCLUDE_ORG_WITH_CHILDREN = "excludeOrgWithChildren";
    public static final String LEVEL = "level";

    // outbound HTTP calls to external Sunbird APIs (via the shared org.igot.common OutboundRequestHandlerServiceImpl)
    public static final String AUTHORIZATION_HEADER = "Authorization";
    public static final String X_AUTH_USER_HEADER = "x-authenticated-user-token";
    public static final String RESPONSE_CODE_KEY = "responseCode";
    public static final String RESPONSE_CODE_OK = "OK";


    public static final String BULK_LINK_SAMPLE_FILE_NAME = "orgHierarchyBulkUploadSample.xlsx";
    public static final String BULK_LINK_EXPORT_FILE_NAME_PREFIX = "orgHierarchyExport_";
    public static final String BULK_LINK_MASTER_DATA_SHEET_NAME = "masterData";
    public static final String BULK_LINK_ORGANIZATION_NAME_COLUMN = "organizationName";
    public static final int BULK_LINK_MASTER_DATA_MAX_ROWS = 1000;
    public static final String XLSX_FILE_EXTENSION = ".xlsx";
    public static final String CONTENT_DISPOSITION_ATTACHMENT_FILENAME_FORMAT = "attachment; filename=\"%s\"";
    public static final String BULK_LINK_UPLOAD_TEMP_FILE_PREFIX = "bulk-link-upload-";
    public static final String BULK_LINK_DOWNLOAD_TEMP_DIR_PREFIX = "bulk-link-download-";
    public static final String ANGLE_BRACKET_OPEN = "<";
    public static final String ANGLE_BRACKET_CLOSE = ">";
    public static final String BULK_LINK_DATE_CREATED_ON_FORMAT = "yyyy-MM-dd'T'HH:mm:ss.SSSXX";
    public static final String CASSANDRA_BULK_UPLOAD_TABLE = "org_hierarchy_mapping_bulk_upload";
    public static final String ROOT_ORG_ID_LOWER = "rootorgid";
    public static final String IDENTIFIER = "identifier";
    public static final String FILE_NAME = "fileName";
    public static final String FILE_PATH = "filePath";
    public static final String DATE_CREATED_ON = "dateCreatedOn";
    public static final String DATE_UPDATED_ON = "dateUpdatedOn";

    public static final String CREATED_BY_CAMEL = "createdBy";
    public static final String TOTAL_RECORDS = "totalRecords";
    public static final String SUCCESSFUL_RECORDS_COUNT = "successfulRecordsCount";
    public static final String FAILED_RECORDS_COUNT = "failedRecordsCount";

    public static final String INITIATED = "INITIATED";
    public static final String IN_PROGRESS = "IN-PROGRESS";
    public static final String SUCCESSFUL = "SUCCESSFUL";

    public static final String ORG_NAME = "orgName";
    public static final String MINISTRY_OR_STATE_ID = "ministryOrStateId";
    public static final String ORG_INDEX_ELASTICSEARCH_CLIENT_BEAN = "orgIndexElasticsearchClient";
    public static final String ORG_MASTER_DATA_CACHE_KEY_PREFIX = "org-master-data:";
    public static final String HIERARCHY_LEVELS_CACHE_KEY_PREFIX = "org-hierarchy-levels:";
    public static final String SCROLL_ID = "_scroll_id";
    public static final String SCROLL_ID_PARAM = "scroll_id";
    public static final String HITS = "hits";
    public static final String SOURCE = "_source";
    public static final String SIZE = "size";
    public static final String SCROLL = "scroll";
    public static final String ES_SEARCH_PATH = "/_search";
    public static final String ES_SEARCH_SCROLL_PATH = "/_search/scroll";
    public static final String HTTP_METHOD_POST = "POST";
    public static final String HTTP_METHOD_DELETE = "DELETE";
    public static final String QUERY = "query";
    public static final String BOOL = "bool";
    public static final String MUST = "must";
    public static final String MUST_NOT = "must_not";
    public static final String SHOULD = "should";
    public static final String MINIMUM_SHOULD_MATCH = "minimum_should_match";
    public static final String TERM = "term";
    public static final String EXISTS = "exists";
    public static final String FIELD = "field";
    public static final String MATCH_PHRASE_PREFIX = "match_phrase_prefix";
    public static final String SCROLL_KEEP_ALIVE_UNIT_MINUTES = "m";
    public static final String RAW_FIELD_SUFFIX = ".raw";
    public static final String MINISTRY_OR_STATE_TYPE = "ministryOrStateType";
    public static final String MINISTRY_OR_STATE_NAME = "ministryOrStateName";
    public static final String ROW_STATUS_SUCCESS = "Success";
    public static final String ROW_STATUS_SKIPPED = "Skipped";
    public static final String RESULT_SHEET_STATUS_COLUMN = "Status";
    public static final String RESULT_SHEET_ERROR_COLUMN = "Error";
    public static final String SYSTEM_ERROR_PREFIX = "System error: ";
    public static final String RESULT_FILE_NAME_PREFIX = "result_";
    public static final String API_ADMIN_ORG_HIERARCHY_INFO = "api.org.hierarchy.admin.info";
    public static final String ORG_COUNT = "org_count";
    public static final String MAX_DEPTH = "maxDepth";
    public static final String MASTER_ORG_HIERARCHY_DATA_CACHE_KEY_PREFIX = "masterOrgHierarchyData:";

    private Constants() {
        throw new IllegalStateException("Utility class");
    }
}
