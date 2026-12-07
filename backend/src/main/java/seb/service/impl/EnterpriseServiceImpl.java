package seb.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import seb.common.BusinessException;
import seb.dto.EnterpriseDTO;
import seb.entity.Enterprise;
import seb.mapper.EnterpriseMapper;
import seb.service.EnterpriseService;
import seb.vo.EnterpriseVO;

import jakarta.annotation.Resource;

@Service
public class EnterpriseServiceImpl implements EnterpriseService {

    @Resource private EnterpriseMapper enterpriseMapper;

    @Override
    public EnterpriseVO my(Long userId) {
        Enterprise e = enterpriseMapper.selectOne(new LambdaQueryWrapper<Enterprise>()
                .eq(Enterprise::getUserId, userId));
        if (e == null) throw new BusinessException("企业资料不存在");
        return EnterpriseVO.of(e);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateMy(Long userId, EnterpriseDTO dto) {
        Enterprise e = enterpriseMapper.selectOne(new LambdaQueryWrapper<Enterprise>()
                .eq(Enterprise::getUserId, userId));
        if (e == null) {
            // 历史 role=3 账号可能没有档案（人工改库、迁移遗漏）：更新时补建，
            // 让他能继续用，而不是卡在「企业资料不存在」。
            e = new Enterprise();
            e.setUserId(userId);
            apply(e, dto);
            enterpriseMapper.insert(e);
            return;
        }
        apply(e, dto);
        enterpriseMapper.updateById(e);
    }

    @Override
    public void createDefault(Long userId, String name) {
        Enterprise e = new Enterprise();
        e.setUserId(userId);
        e.setEnterpriseName(name == null || name.isBlank() ? "未命名企业" : name);
        enterpriseMapper.insert(e);
    }

    private void apply(Enterprise e, EnterpriseDTO dto) {
        e.setEnterpriseName(dto.getEnterpriseName().trim());
        e.setIndustry(dto.getIndustry());
        e.setScale(dto.getScale());
        e.setAddress(dto.getAddress());
        e.setContactPerson(dto.getContactPerson());
        e.setContactPhone(dto.getContactPhone());
        e.setDescription(dto.getDescription());
    }
}
