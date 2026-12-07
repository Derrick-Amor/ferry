package seb.common.sms;

/**
 * 短信通道。
 *
 * <p>抽成接口是为了让「发验证码」这件事可以被替换：本机开发没有接服务商，
 * 用 {@link LoggingSmsSender} 把验证码打进日志；上线换成阿里云/腾讯云短信实现，
 * 只换这一个 Bean，业务代码不动。
 *
 * <p>刻意不在接口里暴露「发送失败要不要抛异常」的细节——实现方失败就抛，
 * 调用方按异常处理；成功即视为已投递。
 */
public interface SmsSender {

    /**
     * 发送验证码。
     *
     * @param phone 手机号
     * @param code  验证码
     */
    void send(String phone, String code);
}
