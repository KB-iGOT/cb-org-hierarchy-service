package com.hierarchyhub.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class OrgLevelRef {

    private final String id;

    private final String name;

    private final String orgLevel;
}
