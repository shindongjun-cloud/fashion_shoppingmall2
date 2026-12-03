package com.fashionshop.code;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/** 공통 코드 그룹 (읽기 전용). 코드 그룹은 SQL(공통 코드 데이터)로만 바뀌어요. */
@Entity
@Immutable
@Table(name = "common_code_group")
public class CommonCodeGroup {

    @Id
    @Column(name = "code_group_id")
    private String codeGroupId;

    @Column(name = "code_group_name")
    private String codeGroupName;

    @Column(name = "domain_type")
    private String domainType;

    @Column(name = "code_location_type")
    private String codeLocationType;

    @Column(name = "code_group_description")
    private String codeGroupDescription;

    @Column(name = "display_order")
    private Integer displayOrder;

    @Column(name = "status")
    private String status;

    protected CommonCodeGroup() {
    }

    public String getCodeGroupId() { return codeGroupId; }
    public String getCodeGroupName() { return codeGroupName; }
    public String getDomainType() { return domainType; }
    public String getCodeLocationType() { return codeLocationType; }
    public String getCodeGroupDescription() { return codeGroupDescription; }
    public Integer getDisplayOrder() { return displayOrder; }
    public String getStatus() { return status; }
}
