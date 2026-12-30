package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.AppConfigResponse
import dev.huelin.watchguru.api.models.ProblemResponse

interface AppConfigControllerApi {
    /**
     * GET api/v1/app-config
     * Oldest and recommended app version per platform, and whether ads are on; public
     * 
     * Responses:
     *  - 200: The versions; a missing value means any version is fine
     *  - 0: Refused or failed. A 401 may come without a body
     *
     * @return [AppConfigResponse]
     */
    @GET("api/v1/app-config")
    suspend fun getAppConfig(): Response<AppConfigResponse>

}
