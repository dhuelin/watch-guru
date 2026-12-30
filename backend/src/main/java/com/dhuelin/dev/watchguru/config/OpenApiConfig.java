package com.dhuelin.dev.watchguru.config;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;

/**
 * The published API contract.
 *
 * <p>Both mobile clients are generated from this document rather than
 * hand-written, so it is the actual interface between three codebases. A change
 * here that is not regenerated shows up as a 400 on a device; the spec-drift
 * check in CI exists to make it show up as a failed build instead.
 */
@Configuration
public class OpenApiConfig {

    private static final String BEARER_SCHEME = "bearerAuth";

    // No license object. OpenAPI 3.1 wants a License to carry an SPDX
    // identifier or a URL, and this project has neither -- "Proprietary" is not
    // an SPDX id. Declaring a name alone fails openapi-generator's validation
    // outright, which would block the very thing this document exists for.
    @Bean
    OpenAPI watchGuruOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Watch Guru API")
                        .version("v1")
                        .description("""
                                Tracking what you have watched and where you left off, for films \
                                and TV series.

                                Every endpoint under /api/v1 requires an OIDC bearer token from a \
                                trusted issuer (Sign in with Apple or Google). The account is \
                                created on the first valid token, so there is no registration \
                                call. Endpoints act on the user the token identifies -- there is \
                                no way to name a different one.

                                Catalog metadata comes from TMDB. This product uses the TMDB API \
                                but is not endorsed or certified by TMDB."""))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("OIDC ID token from Sign in with Apple or Google.")))
                // Applied globally: the handful of unauthenticated paths
                // (health, the spec itself) are not part of this document.
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
    }

    /**
     * Every refusal has one shape (#476). Written once here rather than on
     * each of the operations, with the codes the apps branch on as part of
     * the contract.
     */
    @Bean
    OpenApiCustomizer problemResponses() {
        return api -> {
            StringSchema code = new StringSchema();
            code.setDescription("Why, where the apps can say more than the status does");
            Arrays.stream(ProblemCode.values()).map(ProblemCode::wire).forEach(code::addEnumItem);
            api.getComponents().addSchemas("ProblemResponse", new ObjectSchema()
                    .description("Why a request was refused (RFC 9457)")
                    .addProperty("type", new StringSchema())
                    .addProperty("title", new StringSchema())
                    .addProperty("status", new IntegerSchema())
                    .addProperty("detail", new StringSchema().description("In English, for a developer"))
                    .addProperty("instance", new StringSchema())
                    .addProperty("code", code));
            ApiResponse problem = new ApiResponse()
                    .description("Refused or failed. A 401 may come without a body")
                    .content(new Content().addMediaType("application/problem+json",
                            new MediaType().schema(new Schema<>().$ref("ProblemResponse"))));
            api.getPaths().values().stream().flatMap(path -> path.readOperations().stream())
                    .forEach(operation -> operation.getResponses().addApiResponse(ApiResponses.DEFAULT, problem));
        };
    }
}
