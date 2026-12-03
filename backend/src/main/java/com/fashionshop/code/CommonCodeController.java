package com.fashionshop.code;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 연결 확인용 공개 조회 API: 화면 → 서버 → DB가 이어지는지 보여 줘요. */
@RestController
@Transactional(readOnly = true)
public class CommonCodeController {

    public record GroupDto(String codeGroupId, String codeGroupName, String domainType, String description) {}

    public record CodeDto(String codeId, String codeValue, String adminCodeName, String customerCodeName,
                          String description, Integer displayOrder, String settingValue) {}

    private final CommonCodeGroupRepository groups;
    private final CommonCodeRepository codes;

    public CommonCodeController(CommonCodeGroupRepository groups, CommonCodeRepository codes) {
        this.groups = groups;
        this.codes = codes;
    }

    /** 공통 코드 테이블에 값이 있는 그룹 목록 (기준 테이블에 값이 있는 그룹은 빼요) */
    @GetMapping("/api/common-code-groups")
    public List<GroupDto> groups() {
        return groups.findByCodeLocationTypeAndStatusOrderByDisplayOrder("COMMON_CODE", "ACTIVE").stream()
                .map(g -> new GroupDto(g.getCodeGroupId(), g.getCodeGroupName(), g.getDomainType(), g.getCodeGroupDescription()))
                .toList();
    }

    /** 한 그룹의 코드 목록. 예: /api/common-codes?group=ORDER_STATUS */
    @GetMapping("/api/common-codes")
    public List<CodeDto> codes(@RequestParam String group) {
        if (!groups.existsById(group)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "없는 코드 그룹이에요");
        }
        return codes.findByCodeGroupIdAndStatusOrderByDisplayOrder(group, "ACTIVE").stream()
                .map(c -> new CodeDto(c.getCodeId(), c.getCodeValue(), c.getAdminCodeName(), c.getCustomerCodeName(),
                        c.getCodeDescription(), c.getDisplayOrder(), c.getSettingValue()))
                .toList();
    }
}
