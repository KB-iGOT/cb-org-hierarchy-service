package com.hierarchyhub.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class OrgCountByLevel {

    private final String orgLevel;

    private final int orgCount;
}
