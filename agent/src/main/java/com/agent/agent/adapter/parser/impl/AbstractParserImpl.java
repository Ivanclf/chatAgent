package com.agent.agent.adapter.parser.impl;

import com.agent.agent.adapter.parser.Parser;
import org.springframework.web.multipart.MultipartFile;

public abstract class AbstractParserImpl implements Parser {
    @Override
    public boolean canParse(MultipartFile file) {
        return false;
    }

    @Override
    public boolean canParse(String fileName) {
        return false;
    }

    @Override
    public String parse(MultipartFile file) {
        return "";
    }
}
