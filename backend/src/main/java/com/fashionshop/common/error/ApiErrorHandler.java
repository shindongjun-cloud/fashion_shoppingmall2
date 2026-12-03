package com.fashionshop.common.error;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 업무 규칙 위반(BusinessRuleException)을 화면이 읽기 쉬운 모양으로 돌려줘요.
 *   400 {"message": "첫 번째 문제", "problems": ["문제1", "문제2"]}
 * 화면은 problems를 칸 아래나 버튼 위에 그대로 보여 줘요. (DB 오류 내용은 밖으로 내보내지 않아요)
 */
@RestControllerAdvice
public class ApiErrorHandler {

    @ExceptionHandler(BusinessRuleException.class)
    public ResponseEntity<Map<String, Object>> businessRule(BusinessRuleException e) {
        List<String> problems = e.getProblems();
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("message", problems.isEmpty() ? "요청을 처리할 수 없어요" : problems.get(0), "problems", problems));
    }
}
