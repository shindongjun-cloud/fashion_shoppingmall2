package com.fashionshop.admin;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fashionshop.admin.AdminSessionService.ActiveAdmin;

/** 관리자 계정 화면 API (최고 관리자만, 서비스에서 확인) */
@RestController
public class AdminStaffController {

    private final AdminStaffService staff;
    private final AdminRoleService roles;

    public AdminStaffController(AdminStaffService staff, AdminRoleService roles) {
        this.staff = staff;
        this.roles = roles;
    }

    public record GrantRequest(boolean granted, java.math.BigDecimal limit, String reason, String otp) {
    }

    public record RoleStatusRequest(boolean active, String reason, String otp) {
    }

    /** 역할 권한 표 (최고 관리자만) */
    @GetMapping("/api/admin/roles")
    public AdminRoleService.Matrix roles(@AuthenticationPrincipal ActiveAdmin admin) {
        return roles.matrix(admin);
    }

    @PostMapping("/api/admin/roles/{roleCode}/permissions/{permissionCode}")
    public ResponseEntity<Void> grant(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String roleCode, @PathVariable String permissionCode,
                                      @RequestBody GrantRequest r) {
        roles.change(admin, roleCode, permissionCode, r.granted(), r.limit(), r.reason(), r.otp());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/admin/roles/{roleCode}/status")
    public ResponseEntity<Void> roleStatus(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable String roleCode, @RequestBody RoleStatusRequest r) {
        roles.setActive(admin, roleCode, r.active(), r.reason(), r.otp());
        return ResponseEntity.noContent().build();
    }

    public record ActionRequest(String reason, String otp) {
    }

    @GetMapping("/api/admin/staff")
    public List<AdminStaffService.StaffRow> list(@AuthenticationPrincipal ActiveAdmin admin) {
        return staff.list(admin);
    }

    @PostMapping("/api/admin/staff/{adminId}/unlock")
    public ResponseEntity<Void> unlock(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long adminId, @RequestBody ActionRequest r) {
        staff.unlock(admin, adminId, r.reason(), r.otp());
        return ResponseEntity.noContent().build();
    }

    /** 응답의 임시 비밀번호는 이때 한 번만 보여요 */
    @PostMapping("/api/admin/staff/{adminId}/reissue")
    public AdminStaffService.Reissued reissue(@AuthenticationPrincipal ActiveAdmin admin, @PathVariable long adminId, @RequestBody ActionRequest r) {
        return staff.reissue(admin, adminId, r.reason(), r.otp());
    }
}
