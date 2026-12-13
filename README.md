# Frex Injector
[![CI](https://github.com/Frexpio/authlib-injector/actions/workflows/ci.yml/badge.svg?branch=develop)](https://github.com/Frexpio/authlib-injector/actions/workflows/ci.yml)
[![license agpl-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue.svg?style=flat-square)](COPYING.md)

**Frex Injector is an actively maintained fork of Authlib Injector by the original author.** It builds on the original project and will add new features and improvements beyond the standard Authlib Injector.

Frex Injector enables Minecraft servers to use custom Yggdrasil authentication services while retaining compatibility with the Authlib Injector ecosystem. Existing Java package names and `authlibinjector.*` JVM options are kept for compatibility.

**[See the wiki](https://yushijinhun.github.io/authlib-injector) for protocol documentation and detailed usage instructions.**

## Download
Download the latest Frex Injector build from the [GitHub Actions artifacts](https://github.com/Frexpio/authlib-injector/actions/workflows/ci.yml) or [releases](https://github.com/Frexpio/authlib-injector/releases).

## Build
Dependencies: Gradle, JDK 17+. The target Java platform version is 8.

Run:
```
gradle
```
Build output can be found in `build/libs`.

## Deploy
Configure the Minecraft server with the following JVM parameter:
```
-javaagent:{/path/to/frex-injector.jar}={Authentication Server URL}
```

## Options
```
-Dauthlibinjector.mojangNamespace={default|enabled|disabled}
    Whether to enable Mojang namespace (@mojang suffix).
    It's enabled by default if the authentication server does NOT send feature.no_mojang_namespace option.

    If enabled, virtual player <username>@mojang will have the same skin as premium (Mojang) player <username>.
    For example,
     - /give @p minecraft:skull 1 3 {SkullOwner:"Notch@mojang"}
     - /npc skin Notch@mojang
    will display Notch's skin.

    Note that the virtual player does NOT have the same UUID as its corresponding premium player.
    To distinguish virtual players from actual ones, the most significant bit of time_hi_and_version is set to 1 (see RFC 4122 section 4.1.3).
    For example:
      069a79f4-44e9-4726-a5be-fca90e38aaf5 Notch
      069a79f4-44e9-c726-a5be-fca90e38aaf5 Notch@mojang
    We use this approach because, in RFC 4122, UUID version has only 6 possible values (0~5), which means the most significant is always 0.
    In fact, Mojang uses version-4 (random) UUID, so its corresponding virtual player has a version-12 UUID.

-Dauthlibinjector.mojangProxy={proxy server URL}
    Use proxy when accessing Mojang authentication service.
    Only SOCKS protocol is supported.
    URL format: socks://<host>:<port>

    This proxy setting is used only when accessing Mojang's servers, including for the Mojang namespace and authentication fallback.
    To enable proxy for your customized authentication server, see https://docs.oracle.com/javase/8/docs/technotes/guides/net/proxies.html .

-Dauthlibinjector.mojangFallback={default|enabled|disabled}
    Whether to fall back to Mojang authentication when the custom authentication server rejects a joining player.
    When enabled, session join requests are also sent to Mojang, so it can verify a player if the custom server returns HTTP 204 or another 4xx response for the player's hasJoined request.
    The join access token is sent to Mojang, and UUIDs from the custom and Mojang authentication servers may collide in rare cases.
    Also enable this option in the JVM of clients running Frex Injector; unmodified clients already register their sessions with Mojang directly.

-Dauthlibinjector.legacySkinPolyfill={default|enabled|disabled}
    Whether to polyfill legacy skin API, namely 'GET /skins/MinecraftSkins/{username}.png'.
    It's enabled by default if the authentication server does NOT send feature.legacy_skin_api option.

-Dauthlibinjector.debug (equals -Dauthlibinjector.debug=verbose,authlib)
 or -Dauthlibinjector.debug={comma-separated debug options}
    Available debug options:
     - verbose             enable verbose logging
     - authlib             print logs from Mojang authlib
     - dumpClass           dump modified classes
     - printUntransformed  print classes that are analyzed but not transformed, implies 'verbose'

-Dauthlibinjector.ignoredPackages={comma-separated package list}
    Ignore specified packages. Classes in these packages will not be analyzed or modified.

-Dauthlibinjector.disableHttpd
    Disable local HTTP server.
    Features (see below) depending on local HTTP server will be unavailable:
     - Mojang namespace
     - Legacy skin API polyfill
     - Mojang authentication fallback

-Dauthlibinjector.httpdPort={port}
    Sets the port used by the local HTTP server, defaults to 0 (randomly chosen).

-Dauthlibinjector.noShowServerName
    Do not show authentication server name in Minecraft menu screen.
    By default, Frex Injector alters the --versionType parameter to display the authentication server name.
    This feature can be disabled using this option.

-Dauthlibinjector.mojangAntiFeatures={default|enabled|disabled}
    Whether to turn on Minecraft's anti-features.
    It's disabled by default if the authentication server does NOT send feature.enable_mojang_anti_features option.

    These anti-features include:
     - Minecraft server blocklist
     - The API to query user privileges:
       * Online chat (allowed if the option is disabled)
       * Multiplayer (allowed if the option is disabled)
       * Realms (allowed if the option is disabled)
       * Telemetry (turned off if the option is disabled)
       * Profanity filter (turned off if the option is disabled)

-Dauthlibinjector.profileKey={default|enabled|disabled}
    Whether to enable the profile signing key feature. This feature is introduced in 22w17a, and is used to implement the multiplayer secure chat signing.
    If this this feature is enabled, Minecraft will send a POST request to /minecraftservices/player/certificates to retrieve the key pair issued by the authentication server.
    It's disabled by default if the authentication server does NOT send feature.enable_profile_key option.

-Dauthlibinjector.usernameCheck={default|enabled|disabled}
    Whether to enable username validation. If disabled, Minecraft, BungeeCord and Paper will NOT perform username validation.
    It's disabled by default if the authentication server does NOT send feature.usernameCheck option.
    Turning on this option will prevent players whose username contains special characters from joining the server.
```

## License
Files in the `wiki` subdirectory are licensed as [CC BY-SA 4.0](CC-BY-SA-4.0.txt).

All other files are licensed under the GNU Affero General Public License v3.0 or later, with the upstream "AUTHLIB-INJECTOR" exception. The full text of the AGPLv3 and exception is available in [AGPLv3-with-authlib-injector-exception.txt](AGPLv3-with-authlib-injector-exception.txt).

> **"AUTHLIB-INJECTOR" EXCEPTION TO THE AGPL**
>
> As a special exception, using this work in the following ways does not cause your program to be covered by the AGPL:
> 1. Bundling the unaltered binary form of this work in your program without statically or dynamically linking to it; or
> 2. Interacting with this work through the provided inter-process communication interface, such as the HTTP API; or
> 3. Loading this work as a Java Agent into a Java Virtual Machine.
