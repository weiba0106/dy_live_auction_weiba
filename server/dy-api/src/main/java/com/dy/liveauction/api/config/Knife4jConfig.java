package com.dy.liveauction.api.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Knife4j API 文档配置
 * 启动后访问: http://localhost:8080/doc.html
 */
@Configuration
public class Knife4jConfig {

    /**
     * OpenAPI 元信息，供 Knife4j 文档页展示标题/版本/描述
     *
     * @return OpenAPI 配置对象
     */
    @Bean
    public OpenAPI apiInfo() {
        return new OpenAPI()
                .info(new Info()
                        .title("直播竞拍系统 API")
                        .version("1.0.0")
                        .description("抖音电商直播竞拍全栈系统 - 后端接口文档"));
    }
}
