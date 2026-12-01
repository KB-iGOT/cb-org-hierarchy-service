package com.hierarchyhub.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class OrgHierarchyInfoRequest {

    @NotBlank(message = "parentOrgId is required")
    private String parentOrgId;

    private String childOrgId;

    private boolean includeAllChildren;

    private boolean includeOrgCountByLevel;

    private boolean includeMappedUnderOrg;
}
