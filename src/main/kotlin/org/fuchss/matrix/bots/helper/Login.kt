package org.fuchss.matrix.bots.helper

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.create
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiClientImpl
import de.connect2x.trixnity.clientserverapi.client.classicLogin
import de.connect2x.trixnity.clientserverapi.client.oauth2.ApplicationType
import de.connect2x.trixnity.clientserverapi.client.oauth2.LocalizedField
import de.connect2x.trixnity.clientserverapi.client.oauth2.OAuth2DeviceAuthorizationLoginFlow
import de.connect2x.trixnity.clientserverapi.client.oauth2.oAuth2DeviceAuthorizationLogin
import de.connect2x.trixnity.clientserverapi.model.authentication.IdentifierType
import de.connect2x.trixnity.clientserverapi.model.authentication.LoginType
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import org.fuchss.matrix.bots.IConfig
import org.slf4j.Logger
import org.slf4j.LoggerFactory

private val logger: Logger = LoggerFactory.getLogger("org.fuchss.matrix.bots.helper.Login")

/**
 * Default device display name (classic login) and OAuth2 client name (device login).
 */
const val DEFAULT_DEVICE_DISPLAY_NAME = "matrix-bot-base"

/**
 * Default OAuth2 client URI that is sent during dynamic client registration.
 */
const val DEFAULT_CLIENT_URI = "https://github.com/dfuchss/matrix-bot-base"

/**
 * Default OAuth2 redirect URI that is sent during dynamic client registration.
 * It is required for the registration of a native client, but never used by the device authorization flow.
 */
const val DEFAULT_REDIRECT_URI = "http://localhost/"

private const val DEVICE_AUTHORIZATION_NOT_SUPPORTED = "device authorization not supported"

/**
 * The login method used for a fresh login (i.e., if no session is stored in the data directory).
 */
enum class LoginMethod {
    /** Classic `m.login.password` login with [IConfig.username] and [IConfig.password]. */
    PASSWORD,

    /** OAuth2 device authorization flow (e.g., Matrix Authentication Service / MAS). */
    OAUTH2_DEVICE_AUTHORIZATION
}

/**
 * Thrown if the homeserver does not support the login method selected by the configuration.
 * @see selectLoginMethod
 */
class LoginNotSupportedException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * Select the login method solely based on the configuration: if a (non-blank) password is set, password login is used.
 * Otherwise, the OAuth2 device authorization flow is used.
 * @param config the bot configuration
 * @return the login method to use
 */
fun selectLoginMethod(config: IConfig): LoginMethod = if (config.password.isNullOrBlank()) LoginMethod.OAUTH2_DEVICE_AUTHORIZATION else LoginMethod.PASSWORD

/**
 * Create a [MatrixClient] for the bot. If a session is stored in [IConfig.dataDirectory], it is reused.
 * Otherwise, a new login is performed (see [createAuthProviderData]). The tokens are stored in the database and refreshed automatically.
 * @param config the bot configuration
 * @param deviceDisplayName the display name of the device (password login) or the client name (OAuth2 login)
 * @param clientUri the client URI used for OAuth2 dynamic client registration
 * @param onDeviceCode callback that receives the verification URI and code of the OAuth2 device flow. By default, they are logged.
 * @return the matrix client
 * @throws LoginNotSupportedException if the homeserver does not support the configured login method
 */
suspend fun getMatrixClient(
    config: IConfig,
    deviceDisplayName: String = DEFAULT_DEVICE_DISPLAY_NAME,
    clientUri: String = DEFAULT_CLIENT_URI,
    onDeviceCode: (OAuth2DeviceAuthorizationLoginFlow.AuthRequestData) -> Unit = { logDeviceCode(config, it) }
): MatrixClient {
    val existingMatrixClient = MatrixClient.create(createRepositoriesModule(config), createMediaStoreModule(config), createCryptoDriverModule()).getOrNull()
    if (existingMatrixClient != null) {
        return existingMatrixClient
    }

    val authProviderData = createAuthProviderData(config, deviceDisplayName, clientUri, onDeviceCode = onDeviceCode)
    val matrixClient =
        MatrixClient
            .create(
                createRepositoriesModule(config),
                createMediaStoreModule(config),
                createCryptoDriverModule(),
                authProviderData
            ).getOrThrow()

    if (selectLoginMethod(config) == LoginMethod.OAUTH2_DEVICE_AUTHORIZATION) {
        val expectedLocalpart = config.username.removePrefix("@").substringBefore(":")
        if (matrixClient.userId.localpart != expectedLocalpart) {
            logger.warn(
                "Logged in as ${matrixClient.userId}, but the configured username is ${config.username}. Was the device login approved with the wrong account?"
            )
        }
    }
    return matrixClient
}

/**
 * Perform a fresh login and return the resulting auth data for [MatrixClient.Companion.create].
 * The login method is selected by [selectLoginMethod]:
 * - Password login via `m.login.password`.
 * - OAuth2 device authorization flow: [onDeviceCode] receives a URL and a code that have to be approved in a browser (as the bot's account).
 *   This function suspends until the login is approved (or the code expires).
 * @param config the bot configuration
 * @param deviceDisplayName the display name of the device (password login) or the client name (OAuth2 login)
 * @param clientUri the client URI used for OAuth2 dynamic client registration
 * @param redirectUri the redirect URI used for OAuth2 dynamic client registration (not used by the device flow itself)
 * @param httpClientEngine an optional http client engine (e.g., for tests)
 * @param onDeviceCode callback that receives the verification URI and code of the OAuth2 device flow. By default, they are logged.
 * @return the auth data
 * @throws LoginNotSupportedException if the homeserver does not support the configured login method
 */
suspend fun createAuthProviderData(
    config: IConfig,
    deviceDisplayName: String = DEFAULT_DEVICE_DISPLAY_NAME,
    clientUri: String = DEFAULT_CLIENT_URI,
    redirectUri: String = DEFAULT_REDIRECT_URI,
    httpClientEngine: HttpClientEngine? = null,
    onDeviceCode: (OAuth2DeviceAuthorizationLoginFlow.AuthRequestData) -> Unit = { logDeviceCode(config, it) }
): MatrixClientAuthProviderData {
    val baseUrl = Url(config.baseUrl)
    return when (selectLoginMethod(config)) {
        LoginMethod.PASSWORD -> passwordLogin(baseUrl, config, deviceDisplayName, httpClientEngine)
        LoginMethod.OAUTH2_DEVICE_AUTHORIZATION -> deviceLogin(baseUrl, deviceDisplayName, clientUri, redirectUri, httpClientEngine, onDeviceCode)
    }
}

private suspend fun passwordLogin(
    baseUrl: Url,
    config: IConfig,
    deviceDisplayName: String,
    httpClientEngine: HttpClientEngine?
): MatrixClientAuthProviderData {
    val result =
        MatrixClientAuthProviderData.classicLogin(
            baseUrl = baseUrl,
            identifier = IdentifierType.User(config.username),
            password = config.password,
            initialDeviceDisplayName = deviceDisplayName,
            httpClientEngine = httpClientEngine
        )
    val error = result.exceptionOrNull() ?: return result.getOrThrow()

    // Diagnose only: the login types never select the login method.
    val loginTypes =
        MatrixClientServerApiClientImpl(baseUrl = baseUrl, httpClientEngine = httpClientEngine).use {
            it.authentication.getLoginTypes().getOrNull()
        }
    if (loginTypes != null && loginTypes.none { it is LoginType.Password }) {
        throw notSupported(
            "Homeserver $baseUrl does not support password login (likely migrated to MAS/OAuth2). " +
                "Remove `password` from the config to use device login.",
            error
        )
    }
    throw error
}

private suspend fun deviceLogin(
    baseUrl: Url,
    clientName: String,
    clientUri: String,
    redirectUri: String,
    httpClientEngine: HttpClientEngine?,
    onDeviceCode: (OAuth2DeviceAuthorizationLoginFlow.AuthRequestData) -> Unit
): MatrixClientAuthProviderData {
    val flow =
        MatrixClientAuthProviderData.oAuth2DeviceAuthorizationLogin(
            baseUrl = baseUrl,
            applicationType = ApplicationType.Native,
            clientUri = clientUri,
            redirectUri = redirectUri,
            clientName = LocalizedField(clientName),
            httpClientEngine = httpClientEngine
        )

    val authRequest = flow.createAuthRequest()
    val error = authRequest.exceptionOrNull()
    if (error != null) {
        if ((error is IllegalArgumentException && error.message == DEVICE_AUTHORIZATION_NOT_SUPPORTED) ||
            !supportsDeviceAuthorization(baseUrl, httpClientEngine)
        ) {
            throw notSupported(
                "Homeserver $baseUrl does not support OAuth2 device login (no MAS / device_authorization_endpoint). " +
                    "Set `password` in the config to use password login.",
                error
            )
        }
        throw error
    }

    onDeviceCode(authRequest.getOrThrow())
    return flow
        .waitForLogin()
        .onFailure { logger.error("Device login was not completed (not approved in time?): ${it.message}") }
        .getOrThrow()
}

/**
 * Diagnose only: returns false if the homeserver definitely has no OAuth2 device authorization, true otherwise (incl. unknown).
 */
private suspend fun supportsDeviceAuthorization(
    baseUrl: Url,
    httpClientEngine: HttpClientEngine?
): Boolean {
    val metadata =
        MatrixClientServerApiClientImpl(baseUrl = baseUrl, httpClientEngine = httpClientEngine).use {
            it.authentication.getOAuth2ServerMetadata()
        }
    val error = metadata.exceptionOrNull() ?: return metadata.getOrThrow().deviceAuthorizationEndpoint != null
    return !error.isEndpointNotFound()
}

private fun Throwable.isEndpointNotFound(): Boolean =
    when (this) {
        is MatrixServerException -> {
            statusCode == HttpStatusCode.NotFound || statusCode == HttpStatusCode.MethodNotAllowed ||
                errorResponse is ErrorResponse.Unrecognized
        }

        is ClientRequestException -> {
            response.status == HttpStatusCode.NotFound || response.status == HttpStatusCode.MethodNotAllowed
        }

        else -> {
            false
        }
    }

private fun notSupported(
    message: String,
    cause: Throwable
): LoginNotSupportedException {
    logger.error(message)
    return LoginNotSupportedException(message, cause)
}

private fun logDeviceCode(
    config: IConfig,
    request: OAuth2DeviceAuthorizationLoginFlow.AuthRequestData
) {
    logger.warn(deviceCodeMessage(config, request))
}

internal fun deviceCodeMessage(
    config: IConfig,
    request: OAuth2DeviceAuthorizationLoginFlow.AuthRequestData
): String {
    val instruction =
        request.verificationUriComplete?.let { "open $it (code: ${request.userCode})" }
            ?: "open ${request.verificationUri} and enter the code ${request.userCode}"
    return "Login required: $instruction and approve the login as ${config.username}. Waiting for approval ..."
}
