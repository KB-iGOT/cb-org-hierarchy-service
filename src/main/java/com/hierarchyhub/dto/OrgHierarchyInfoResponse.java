package com.hierarchyhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Getter
@AllArgsConstructor
public class OrgHierarchyInfoResponse {

    private final Boolean isChildOrg;

    private final Integer orgCount;

    private final List<OrgCountByLevel> orgCountByLevel;

    private final String orgLevel;

    private final String orgName;

    private final OrgLevelRef mappedUnderOrg;
}
