package com.fashionshop.code;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/** 공통 코드 (읽기 전용). 코드ID = "그룹ID.코드값" (예: ORDER_STATUS.PAID) */
@Entity
@Immutable
@Table(name = "common_code")
public class CommonCode {

    @Id
    @Column(name = "code_id")
    private String codeId;

    @Column(name = "code_group_id")
    private String codeGroupId;

    @Column(name = "code_value")
    private String codeValue;

    @Column(name = "admin_code_name")
    private String adminCodeName;

    @Column(name = "customer_code_name")
    private String customerCodeName;

    @Column(name = "code_description")
    private String codeDescription;

    @Column(name = "display_order")
    private Integer displayOrder;

    @Column(name = "setting_value")
    private String settingValue;

    @Column(name = "status")
    private String status;

    protected CommonCode() {
    }

    public String getCodeId() { return codeId; }
    public String getCodeGroupId() { return codeGroupId; }
    public String getCodeValue() { return codeValue; }
    public String getAdminCodeName() { return adminCodeName; }
    public String getCustomerCodeName() { return customerCodeName; }
    public String getCodeDescription() { return codeDescription; }
    public Integer getDisplayOrder() { return displayOrder; }
    public String getSettingValue() { return settingValue; }
    public String getStatus() { return status; }
}
