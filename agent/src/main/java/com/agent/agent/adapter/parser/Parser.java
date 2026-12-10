package com.agent.agent.adapter.parser;

import org.springframework.web.multipart.MultipartFile;

public interface Parser {

    boolean canParse(MultipartFile file);

    boolean canParse(String fileName);

    String parse(MultipartFile file);
}
