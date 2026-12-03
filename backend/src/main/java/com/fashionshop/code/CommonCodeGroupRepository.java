package com.fashionshop.code;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CommonCodeGroupRepository extends JpaRepository<CommonCodeGroup, String> {

    List<CommonCodeGroup> findByCodeLocationTypeAndStatusOrderByDisplayOrder(String codeLocationType, String status);
}
