# Security policy

znode stores each Muse login only inside that slot's Android WebView data
directory on the user's phone. There is no znode server and no znode account.

## Reporting a problem
Please do not post tokens, cookies, passwords, keystores, or private chat
screenshots in a public issue. Open a minimal issue describing the impact
and affected version, and ask for a private contact route if details are
sensitive.

## Signing keys
Release APKs must be signed with the maintainer's keystore. That keystore is
never in this repository. If you build znode yourself, your build uses your
own key and cannot update over a maintainer-signed install.
