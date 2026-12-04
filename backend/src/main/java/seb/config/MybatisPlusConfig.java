package seb.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MybatisPlusConfig {

    /**
     * 分页插件。
     *
     * <p><b>为什么必须 setMaxLimit：</b> 课程/岗位列表是公开接口（{@code /api/course/list}、
     * {@code /api/job/list} 不需要登录），而 {@code size} 直接来自请求参数、
     * 一路上没有任何钳制；不设上限时 {@code ?size=1000000} 会把全表拉出来，
     * 再经 {@code ListCache} 序列化写进 Redis，内存与带宽一起打满。
     *
     * <p>这里统一兜在 100。业务侧 {@code InterviewServiceImpl} 自己还做了一次
     * {@code Math.min(size, 50)}，两道闸不冲突——内层更严就以更严的为准。
     *
     * @return 已注册分页拦截器的 MyBatis-Plus 拦截器链
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        // 公开接口 size 上限 100，防止一次请求把全表拉出来
        pagination.setMaxLimit(100L);
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }
}
