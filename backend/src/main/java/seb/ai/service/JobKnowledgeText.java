package seb.ai.service;

import seb.entity.Job;

import java.math.BigDecimal;

/**
 * 把一条职位记录拼成可读文本（也是向量化的原文）。
 *
 * <p>抽成工具类是因为它有两个使用方，且两边必须完全一致：
 * <ul>
 *   <li>{@link JobKnowledgeSyncService}：写 {@code knowledge_doc.content}；</li>
 *   <li>{@link seb.ai.service.impl.KnowledgeRetrievalServiceImpl}：岗位刚上架、
 *       知识文档还没同步时，按条件检索要能直接从 {@code job} 表拼出同一段文字，
 *       否则「职位页有、AI 说没有」会一直存在。</li>
 * </ul>
 * 两处各写一份的话，字段名或薪资格式一改就会漂。
 */
public final class JobKnowledgeText {

    private JobKnowledgeText() {
    }

    /**
     * 拼一条职位的检索正文。
     *
     * <p>先列结构化字段，再贴原始描述：字段决定「能不能被条件命中」
     * （城市、薪资、学历都是用户会直接问的词），描述决定「能不能被语义命中」。
     *
     * @param job 职位
     * @return Markdown 正文
     */
    public static String content(Job job) {
        if (job == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("## 基本信息\n");
        sb.append("- 公司：").append(nullToDash(job.getCompanyName())).append('\n');
        sb.append("- 岗位：").append(nullToDash(job.getJobName())).append('\n');
        sb.append("- 城市：").append(nullToDash(job.getCity())).append('\n');
        sb.append("- 薪资：").append(formatSalary(job.getSalaryMin(), job.getSalaryMax())).append('\n');
        sb.append("- 学历：").append(nullToDash(job.getEducation())).append('\n');
        sb.append("- 经验：").append(nullToDash(job.getExperience())).append('\n');
        sb.append("- 方向：").append(nullToDash(job.getJobCategory())).append("\n\n");
        sb.append("## 岗位描述\n").append(nullToDash(job.getDescription())).append('\n');
        return sb.toString();
    }

    /**
     * 引用卡片上的标题：公司在前，岗位在后。
     *
     * @param job 职位
     * @return 形如「星海科技有限公司 · Java 后端开发工程师」
     */
    public static String title(Job job) {
        if (job == null) {
            return "";
        }
        String company = job.getCompanyName() == null ? "" : job.getCompanyName().trim();
        String name = job.getJobName() == null ? "" : job.getJobName().trim();
        String title = company.isEmpty() ? name : company + " · " + name;
        return title.length() <= 200 ? title : title.substring(0, 200);
    }

    /**
     * 薪资格式化。字段可能为空，缺一个就只写另一个。
     *
     * @param min 下限
     * @param max 上限
     * @return 形如「15000-25000 元/月」；都为空时返回「面议」
     */
    public static String formatSalary(BigDecimal min, BigDecimal max) {
        if (min == null && max == null) {
            return "面议";
        }
        if (min == null) {
            return max.stripTrailingZeros().toPlainString() + " 元/月以内";
        }
        if (max == null) {
            return min.stripTrailingZeros().toPlainString() + " 元/月起";
        }
        return min.stripTrailingZeros().toPlainString() + "-"
                + max.stripTrailingZeros().toPlainString() + " 元/月";
    }

    private static String nullToDash(String value) {
        return value == null || value.isBlank() ? "未填写" : value.trim();
    }
}
