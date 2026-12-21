# Matrix Bot Base

This repository contains an abstraction layer to build bots using [Trixnity](https://trixnity.gitlab.io/trixnity/).

I'm typically online in the [Trixnity channel](https://matrix.to/#/#trixnity:imbitbu.de). So feel free to tag me there if you have any questions.

## Usage

To use this library, you need to add it as a dependency to your project. You can do this by adding the following to your `pom.xml`:

```xml
<dependency>
    <groupId>org.fuchss</groupId>
    <artifactId>matrix-bot-base</artifactId>
    <version>VERSION</version>
</dependency>
```

This library contains helper classes to build bots.
Start by defining the creation of bot by creating a `Main.kt` file:

```kotlin
private lateinit var commands: List<Command>

fun main() {
    Backend.set(DefaultBackend)
    
    runBlocking {
        val config: IConfig = // Load config here 
            commands = listOf(HelpCommand(config, "FancyBot") { commands }, QuitCommand(), LogoutCommand(), ChangeUsernameCommand(), /* Custom commands here */)

        // Reuses the session from config.dataDirectory or logs in (password or OAuth2 device login, see below)
        val matrixClient = getMatrixClient(config, deviceDisplayName = "FancyBot")

        val matrixBot = MatrixBot(matrixClient, config)
        matrixBot.subscribeContent { event -> handleCommand(commands, event, matrixBot, config) }
        matrixBot.subscribeContent { encryptedEvent -> handleEncryptedCommand(commands, encryptedEvent, matrixBot, config) }

        val loggedOut = matrixBot.startBlocking()

        // These lines will be reached if the bot shuts down
        if (loggedOut) {
            // Cleanup database stuff as you like (e.g., delete database files)
            val databaseFiles = listOf(File(config.dataDirectory + "/database.mv.db"), File(config.dataDirectory + "/database.trace.db"))
            databaseFiles.filter { it.exists() }.forEach { it.delete() }
        }
    }
}
```

You also need a suitable configuration for your bot. You may use a class like this:

```kotlin
/**
 * This is the configuration template of the mensa bot.
 * @param[prefix] the command prefix the bot listens to. By default, "bot"
 * @param[baseUrl] the base url of the matrix server the bot shall use
 * @param[username] the username of the bot's account
 * @param[password] the password of the bot's account (optional, omit it to use OAuth2 device login)
 * @param[dataDirectory] the path to the databases and media folder
 * @param[admins] the matrix ids of the admins. E.g. "@user:invalid.domain"
 * @param[users] the matrix ids of the authorized users or servers. E.g. "@user:invalid.domain" or ":invalid.domain"
 */
data class Config(
    @JsonProperty override val prefix: String = "bot",
    @JsonProperty override val baseUrl: String,
    @JsonProperty override val username: String,
    @JsonProperty override val password: String? = null,
    @JsonProperty override val dataDirectory: String,
    @JsonProperty override val admins: List<String>,
    @JsonProperty override val users: List<String>,
) : IConfig {
    companion object {
        private val log: Logger = LoggerFactory.getLogger(Config::class.java)

        /**
         * Load the config from the file path. You can set "CONFIG_PATH" in the environment to override the default location ("./config.json").
         */
        fun load(): Config {
            val configPath = System.getenv("CONFIG_PATH") ?: "./config.json"
            val configFile = File(configPath)
            if (!configFile.exists()) {
                error("Config ${configFile.absolutePath} does not exist!")
            }

            val config: Config = ObjectMapper().registerKotlinModule().readValue(configFile)
            log.info("Loaded config ${configFile.absolutePath}")
            config.validate()
            return config
        }
    }
}
```

This creates a bot that can be used to handle text messages. The bot will automatically handle the following commands:

* `help` - Shows a list of all available commands
* `quit` - Quits the bot
* `logout` - Quits the bot and logs out all sessions
* `name {username}` - Changes the username of the bot

## Login

`getMatrixClient(config)` (package `org.fuchss.matrix.bots.helper`) reuses the session stored in `dataDirectory`.
Only if there is no session yet, it logs in. The configuration decides how:

* `password` is set: classic password login (`m.login.password`) with `username` and `password`.
* `password` is omitted (or empty): OAuth2 device login, e.g., for homeservers using the [Matrix Authentication Service (MAS)](https://element-hq.github.io/matrix-authentication-service/) like matrix.org.

If the homeserver does not support the configured method, the bot logs an error and throws a `LoginNotSupportedException` that tells you whether to add or remove `password`.

### Login on MAS/OAuth2 servers

1. Remove `password` from your `config.json` (keep `baseUrl` and `username`).
2. Start the bot with an empty `dataDirectory`. It logs a URL and a code, e.g. `Login required: open https://account.example.org/link?code=ABCD-EFGH ...`.
3. Open the URL in a browser, log in **as the bot account** and approve the login. The bot continues automatically.
4. The tokens are stored in the database in `dataDirectory` and refreshed automatically. Restarts need no further interaction.

You have to approve again only if the session is gone, i.e., after deleting the database or after a logout (e.g., the `logout` command or removing the session in your account management).
