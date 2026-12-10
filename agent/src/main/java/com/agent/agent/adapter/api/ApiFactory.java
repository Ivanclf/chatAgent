package com.agent.agent.adapter.api;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class ApiFactory {

    @Resource
    private Map<String, Api> apiMap;
}
