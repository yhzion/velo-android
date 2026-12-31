# Connect to a Rex server

You need a 64-bit ARM device running Android 11 or later and a computer running a Rex server. Velo connects to the server; it does not run one.

1. Download `velo-<tag>-arm64-v8a.apk` from [GitHub Releases](https://github.com/yhzion/velo-android/releases/latest) and install it on your phone. The `.sha256` file beside it holds the APK's digest.
2. Add the server, over Tailscale or by its address, as described below.
3. Open the server and select the session and tab you want to continue.

## Over Tailscale

Velo runs its own Tailscale node, so the phone needs no Tailscale app or VPN.

On Tailscale, the tailnet needs MagicDNS and HTTPS certificates. Its admin turns them on in the DNS page of the admin console: enable MagicDNS if it is off, then under **HTTPS Certificates** select **Enable HTTPS** (see [Enabling HTTPS](https://tailscale.com/kb/1153/enabling-https)). Each certificate goes into a public ledger, so the machine name of the server's node and the tailnet DNS name become public. Without MagicDNS and HTTPS certificates, Velo finds no server ("No computer that runs Rex was found on this tailnet."), and `rex server tailscale pair` fails. After step 1, `rex server status` on the computer shows an `https:` address under `tailscale:` when the tailnet is ready.

1. On the computer running Rex, run `rex server tailscale on`. The server then serves its API on your tailnet. The first time, it asks you to log in: the login link appears in the server log and in `rex server status`. The setting lasts until the server restarts; start the server with `--tailscale` to keep it. To let other members of the tailnet in too, run `rex server tailscale on --allow-tailnet-members`; to keep that, start the server with `--tailscale-allow-tailnet-members`. Every member the tailnet's access rules admit can then reach the server. A later plain `rex server tailscale on` turns members off again, so pass `--allow-tailnet-members` every time you run it.
2. In Velo, tap **Log in to Tailscale** and log in once, in the browser, with the Tailscale account that owns the server's node. If the server lets other members in (step 1), a member logs in with their own account.
3. Velo lists the Rex servers it finds on that tailnet. Tap **Connect** beside one; Velo saves it and connects.

**Settings → Remote Hosts → This device → Tailscale** shows what the node is doing: *Contacting Tailscale…*, *Waiting for the sign-in…*, *Finding a relay…* or *Connected*. Under it are the relay in use (the code of the region whose relay the node uses, such as `fra`), how many devices are visible (the ones online), and whether UDP works. Tailscale's health warnings stand under them, sorted (the node collects them from a map, so its own order changes between reads). After 15 seconds without connecting, the first line says **Can't connect** and gives the reason: the first warning, or what the node says it is doing. The start screen's first step says the same after the same 15 seconds. A connection counts from the node's start, or from the network's return.

When Velo is off screen and its node, which was running, is logged out, stops, or needs the tailnet's approval, Velo posts one notification, on Android's **Tailscale** notification channel. Tap it to open the node's page in Settings, where you log in again. The notification goes once the node runs again, or when you turn the node off or log out. Velo posts none for a node you turned off or logged out yourself, or for one that has not finished its first login. While Android does not let Velo post notifications, none appears.

Instead of step 3, you can scan the server's QR code. On the computer, run `rex server tailscale pair`. In Velo, choose **Add by QR code or address**, then **Scan QR code**. The code holds only the server's tailnet address, so the phone must be on the tailnet first (step 2).

**Log in to Tailscale** and **Add by QR code or address** are on the start screen, which Velo shows while no server is saved, or while you disconnected every saved server ([Disconnect a server](#disconnect-a-server)). After that, log in under **Settings → Remote Hosts → This device → Tailscale**, and add a server with **Add Remote…** in the sidebar or in **Settings → Remote Hosts → Saved**. The sidebar also lists the servers found on the tailnet.

To join Headscale or another self-hosted tailnet, open **Advanced** on the sign-in card and enter your HTTPS **Control server** address. Leave it empty for Tailscale. To change servers after signing in, log out first; turning the node off keeps its login.

A self-hosted control server issues no HTTPS certificates, so on such a tailnet Velo finds a Rex server at its tailnet listener. Start the server with `rex server run --extra-listen tailnet://:7297`; it serves plain HTTP inside the tailnet. With Tailscale's own control server nothing changes: a server is found at its `https:` address only.

**Send logs to Tailscale** is off: Velo's node sends no logs to Tailscale. A tailnet with network flow logging turned on turns such a node away, and Velo says that the tailnet needs Tailscale's logs. To join it, turn the switch on. It is in **Settings → Remote Hosts → This device → Tailscale**, under the sign-in button, also before the first login; beside the reason there is **Turn on** too, on the start screen, in Settings and on the screen that adds a server. The node then starts again and keeps its sign-in, and sends Tailscale's logs and the tailnet's network flow logs to Tailscale. Turning the switch either way starts the node again.

## By address

On the start screen, choose **Add by QR code or address**; later, choose **Add Remote…**. Type the address and tap **Add**.

While Velo's Tailscale node is running, Velo opens every `https://` and `http://` connection through it. The node passes a host outside the tailnet on to the phone's own network. In any other state, such as off or waiting for a login, Velo connects over the phone's own network. An `ssh://` address goes through the node only when its host is on the tailnet.

An address outside a tailnet needs no Tailscale login. A tailnet name such as `rex.example.ts.net` resolves only on the tailnet: log in to Tailscale in Velo, or run the Tailscale app on the phone, with an account the server admits (step 2).

When a newly added address does not answer, Velo offers **Log in to Tailscale** only where a tailnet reaches it: a name under `.ts.net`, a name under the MagicDNS suffix of the tailnet Velo last joined (which a self-hosted control server names itself), or an address in 100.64.0.0/10 on a phone that has been on a tailnet. Another VPN's name or address, such as NetBird's or ZeroTier's, belongs to that network, which a Tailscale login cannot open, so Velo offers no sign-in for it. The offer is also gone while Velo's node is running, and when the host answered at all.

| You type | Velo connects to |
| --- | --- |
| `rex.example.ts.net` | HTTPS on port 443, then on port 7297 if nothing there answers: an address without a scheme is HTTPS |
| `rex.example.com:8443` | HTTPS on port 8443 |
| `rex.example.ts.net:443` | HTTPS on port 443 only: a port you type is used as it is, and the address is saved with it |
| `https://192.0.2.29`, `https://[2001:db8::1]:8443` | HTTPS to an IPv4 or IPv6 address |
| `http://192.0.2.29:7890` | plain HTTP, without TLS |
| `https://alice@studio.example` | the account `alice` on that machine, when its Rex runs a login server: each account is a separate remote |
| `ssh://user@rex.example.com`, `ssh://user@host:2222` | that user's Rex server on that host, over SSH (port 22 unless you give one) |

An address without a port is tried on 443 first, then on 7297, the port Tailscale Serve uses by default. Velo keeps the first port where a Rex server answers, so a server on 443 connects as before, a port that stays silent gives way after half the wait, and a computer that is off is reported after one wait, not one per port. When neither port reaches a server, the failure says how far the connection got and which other port was tried, such as `nothing answered at rex.example.ts.net:7297 (TailnetDialFailed); port 443 was tried too` or `the server at rex.example.ts.net:443 did not answer the upgrade (Timeout); port 7297 was tried too`, so a computer that is off does not look like a server that stalls. Every later connection of that remote goes to the port that answered, and each port's server gets only the reconnect token it issued itself. An address that names a port is used as it is, `:443` too. The search for servers on the tailnet asks 7297 only after 443 did not answer, within the same time for both.

HTTPS to an IP address works only when the server's certificate names that address. Rex's tailnet certificate names only its `ts.net` name, so `https://100.x.y.z` fails the certificate check: use the `ts.net` name instead.

Velo refuses an address that holds a password (`https://me:pw@host`), an account that is not a plain login name (letters, digits, `.`, `_` and `-`, not starting with `-`, as in `https://-x@host`), an SSH address without a user (`ssh://host`) or with a path after the host, and other schemes such as `wss://`.

An account in an `https://` or `http://` address goes to the server with every connection of that remote, as the Rex CLI sends it: a login server hands the connection to that account's Rex server. Without an account, the login server picks the caller's default. When it refuses the account, the error says why in the server's words, and names the accounts it offers when it needs one in the address. A server without a login server ignores the account.

Velo does not encrypt `http://`. To a server on your tailnet, Tailscale encrypts the traffic; anywhere else, use `https://` or `ssh://`.

Over SSH, Velo logs in with the phone's own key, a key you import, a password or the host's prompts. The first time, it shows the host key's fingerprint and asks you to trust it. If the host later presents another key, Velo blocks the connection. It then finds the Rex server's socket on that host as the desktop app does, and starts the server if it is not running.

While a login waits, the host may send a message, such as the address of a page where you approve the login. Velo shows it under **This host is waiting**. A tap on an `http` or `https` address in it opens your browser, and **Open** does the same when the message has one `https` address. Velo opens nothing on its own. The host wrote the message, so read the address before you tap it. Any other kind of link stays plain text, and so does an address that hides where it leads or is cut short.

Velo also takes a socket path (`/path/to/rex.sock` or `unix:///path/to/rex.sock`), but that path is on the phone. Android keeps each app's files to itself, so Velo cannot open the socket of a Rex server that another app, such as Termux, runs on the same phone. To reach a Rex server in Termux, use Termux's SSH server (`ssh://user@127.0.0.1:8022`) or that server's own tailnet name. To reach the socket on a computer, use its `ssh://` address.

## When a server does not answer

When Velo cannot reach a saved server, it tries again on its own for as long as the server stays down. The first tries come quickly: after 1 second, then after 2, 4 and 8 seconds. The later ones are far apart, so that a computer that is asleep or off cannot fill up the phone's Tailscale connection: 8 seconds, then 30 seconds, then every 2 minutes. Velo does not check quietly first whether the computer answers: a try is the connection itself. A terminal's own stream is tried again on the same gaps. A server that takes a terminal's connection and then says nothing does not leave the terminal empty for good either: that try is given up after 10 seconds.

When a try succeeds, when you choose **Reconnect**, and when Velo starts, the gaps start again from 1 second. **Reconnect** also ends the wait for the next try at once. Without it, a computer that has just woken up is reached at the next try, up to 2 minutes later. Velo can keep running while you are in another app: opening it again starts the gaps over from 1 second too. It tries at once when a wait between tries is under way; when a try is already dialing, the next try comes 1 second after that try fails. When the phone's network comes back, Velo tries the servers it could not reach again at once too.

A failure that trying again cannot mend, such as an SSH host key that changed, is not retried: that server waits for **Reconnect**.

## Disconnect a server

Choose **Disconnect** in a saved server's `…` menu, in the sidebar or in **Settings → Remote Hosts → Saved**, to close the connection without removing the server. It asks nothing, because nothing is lost: Velo keeps the server, its sessions and your sign-in (its reconnect token, and for `ssh://` the host key you trusted and a saved password), and sends nothing to that computer until you choose **Connect** in the same menu: no connection, no retry, no SSH question, and no probe from the search for servers on the tailnet. A reply button on one of its old notifications says that the server is disconnected instead of sending. The choice survives a restart of Velo. In the sidebar the row stays, greyed and marked **Disconnected**, and its menu offers **Connect** instead of **New Session**. While every saved server is disconnected, the start screen lists them under **Saved computers**, each with **Connect**. A home screen shortcut or a notification that points to a disconnected server says so and offers **Connect** instead of connecting.

## QR scanning and privacy

ZXing reads pairing QR codes on your device. The scanner does not upload camera frames, decoded results, or scanner usage metrics. Velo takes only an `https://` address from a code. On the start screen's **Add by QR code or address**, Velo saves that server and connects to it. In **Add Remote…**, the scan only fills the address field, and you tap **Add**. Velo refuses a code that holds anything else, such as an `ssh://` login or a socket path: type that address instead. Rex's App Store code and the pairing link of Rex for Mac's **Pair from Another Device** are refused too, and Velo says to scan the code of `rex server tailscale pair` instead. It says the same when another app opens that pairing link in Velo, or when you tap one in a terminal. Velo neither uses nor stores such a link, which holds a one-time token. You can enter a server address instead of granting camera access.
