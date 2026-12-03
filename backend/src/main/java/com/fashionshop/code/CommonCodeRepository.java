package com.fashionshop.code;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CommonCodeRepository extends JpaRepository<CommonCode, String> {

    List<CommonCode> findByCodeGroupIdAndStatusOrderByDisplayOrder(String codeGroupId, String status);
}
