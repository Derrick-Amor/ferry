package seb.controller;

import seb.auth.UserContext;
import seb.common.Result;
import seb.dto.EnterpriseDTO;
import seb.service.EnterpriseService;
import seb.vo.EnterpriseVO;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;

/** 企业资料（契约 N22/N23，仅 role=3）。 */
@RestController
@RequestMapping("/api/enterprise")
public class EnterpriseController {

    @Resource
    private EnterpriseService enterpriseService;

    @GetMapping("/my")
    public Result<EnterpriseVO> my() {
        return Result.ok(enterpriseService.my(UserContext.getUserId()));
    }

    @PutMapping("/my")
    public Result<Void> updateMy(@Validated @RequestBody EnterpriseDTO dto) {
        enterpriseService.updateMy(UserContext.getUserId(), dto);
        return Result.ok();
    }
}
