package tech.seexun.jknow.web.core.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tech.seexun.jknow.common.config.JknowConfig;
import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * Swagger2的接口配置
 *
 * @author jknow
 */
@Configuration
public class SwaggerConfig
{
    /** 系统基础配置 */
    @Autowired
    private JknowConfig jknowConfig;

    /**
     * 自定义的 OpenAPI 对象
     */
    @Bean
    public OpenAPI customOpenApi()
    {
        return new OpenAPI().components(new Components()
            // 设置认证的请求头
            .addSecuritySchemes("apikey", securityScheme()))
            .addSecurityItem(new SecurityRequirement().addList("apikey"))
            .info(getApiInfo());
    }

    @Bean
    public SecurityScheme securityScheme()
    {
        return new SecurityScheme()
            .type(SecurityScheme.Type.APIKEY)
            .name("Authorization")
            .in(SecurityScheme.In.HEADER)
            .scheme("Bearer");
    }

    /**
     * springdoc 默认拿 Boot 的 Jackson 3 mapper（驼峰）建 schema，而知识接口的线上
     * 契约是蛇形（KnowledgeJacksonConfig 的 Jackson 2 全局策略，expires_at/table_name）——
     * 文档按同一份蛇形 mapper 建模，别让对接的人对着驼峰字段名猜（MP4）。
     */
    @Bean
    public ModelResolver springdocModelResolver(
            @Qualifier("jackson2ObjectMapper") com.fasterxml.jackson.databind.ObjectMapper snakeMapper) {
        return new ModelResolver(snakeMapper);
    }

    /**
     * 添加摘要信息
     */
    public Info getApiInfo()
    {
        return new Info()
            // 设置标题
            .title("jknow 企业知识图谱平台 API")
            // 描述
            .description("知识库 / 本体 / 检索 / 对话与系统管理的接口文档。"
                    + "文档默认关闭，用 JKNOW_API_DOCS_ENABLED=true 开启。")
            // 作者信息
            .contact(new Contact().name(jknowConfig.getName()))
            // 版本
            .version(jknowConfig.getVersion());
    }
}
