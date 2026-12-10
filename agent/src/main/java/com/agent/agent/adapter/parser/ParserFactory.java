package com.agent.agent.adapter.parser;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class ParserFactory {

    @Resource
    private Map<String, Parser> parserMap;
}
