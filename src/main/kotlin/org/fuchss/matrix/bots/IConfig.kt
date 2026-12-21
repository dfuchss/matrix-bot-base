package org.fuchss.matrix.bots

/**
 * Configuration interface for Matrix bot instances.
 *
 * This interface defines all required configuration parameters for a Matrix bot,
 * including authentication credentials, server connection details, authorization
 * settings, and storage paths.
 *
 * Implementations must provide:
 * - Matrix server connection details ([baseUrl], [username], optionally [password])
 * - Command prefix for bot interaction ([prefix])
 * - Authorization lists ([admins], [users])
 * - Local storage path ([dataDirectory])
 *
 * The [validate] method should be called after configuration initialization to
 * ensure all required fields are properly set.
 *
 * Example implementation:
 * ```kotlin
 * class BotConfig : IConfig {
 *     override val prefix = "mybot"
 *     override val baseUrl = "https://matrix.example.org"
 *     override val username = "botuser"
 *     override val password = "secret"
 *     override val dataDirectory = "/var/lib/mybot"
 *     override val admins = listOf("@admin:example.org")
 *     override val users = listOf(":example.org")
 * }
 * ```
 */
interface IConfig {
    /**
     * The command prefix the bot listens to. E.g., "bot"
     */
    val prefix: String

    /**
     * The base url of the matrix server. E.g., "https://matrix.invalid.domain"
     */
    val baseUrl: String

    /**
     * The username of the bot's account.
     */
    val username: String

    /**
     * The password of the bot's account. Optional.
     *
     * If set (not null and not blank), the bot logs in with `m.login.password`.
     * If not set, the bot uses the OAuth2 device authorization flow (e.g., for homeservers using the Matrix Authentication Service).
     * Implementations may override this with a non-null [String].
     */
    val password: String?
        get() = null

    /**
     * The path to the databases and media folder
     */
    val dataDirectory: String

    /**
     * The matrix ids of the admins. E.g. "@user:invalid.domain"
     */
    val admins: List<String>

    /**
     * The matrix ids of the authorized users or servers. E.g. "@user:invalid.domain" or ":invalid.domain"
     */
    val users: List<String>

    fun validate() {
        if (prefix.isBlank()) {
            error("Please verify that prefix is not empty!")
        }

        if (baseUrl.isBlank() || username.isBlank()) {
            error("Please verify that baseUrl and username are not empty!")
        }

        if (dataDirectory.isBlank()) {
            error("Please verify that dataDirectory is not empty!")
        }
        if (admins.isEmpty()) {
            error("No admins specified. This is not allowed. Please specify at least one admin.")
        }
    }
}
