package com.fashionshop.common.error;

import java.util.List;

/** 앱이 지키는 업무 규칙(예: 판매 관문 P-28)을 어겼을 때. 메시지에 조건 번호를 넣어요. */
public class BusinessRuleException extends RuntimeException {

    private final List<String> problems;

    public BusinessRuleException(String message) {
        this(List.of(message));
    }

    public BusinessRuleException(List<String> problems) {
        super(String.join(" / ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> getProblems() {
        return problems;
    }
}
