package seb.service;

import seb.dto.EnterpriseDTO;
import seb.vo.EnterpriseVO;

/** 企业资料（role=3）。 */
public interface EnterpriseService {

    /**
     * 我的企业资料。
     *
     * @param userId 账号ID
     * @return 企业资料
     * @throws seb.common.BusinessException 资料不存在时
     */
    EnterpriseVO my(Long userId);

    /**
     * 新建/更新企业资料（一条 user 只会有一行）。
     *
     * @param userId 账号ID
     * @param dto    企业资料
     */
    void updateMy(Long userId, EnterpriseDTO dto);

    /**
     * 注册企业账号时创建默认档案（与 user 同一事务）。
     *
     * @param userId 新账号ID
     * @param name   企业名称（昵称/登录名兜底）
     */
    void createDefault(Long userId, String name);
}
