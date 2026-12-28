# Notifications through Coco Cloud

One app that receives notifications for the other apps on the phone, and the server that passes them to it. It speaks open
standards on both sides, so any app that speaks UnifiedPush can use it, and our apps can use another distributor (ntfy…).

```
app's server ──POST /p/<address> (Web Push, sealed)──► workers/push ──socket or FCM──► Coco Cloud ──broadcast──► the app
```

- **Sealed**: the app makes a key pair, its server seals each message for it (RFC 8291, `aes128gcm`; `packages/push/src/webpush.ts`
  and `core:push-unified`). Neither this server nor Google can read it.
- **UnifiedPush AND_3** between the apps on the phone (`core:push`, `UnifiedPush.kt`). An app is known by what Android says about
  the sender, never by what the message claims.

## For other servers

`POST /p/<address>` with `content-encoding: aes128gcm`, optional `ttl` (seconds) and `topic`. No sign-in: the address is the secret,
and it isn't logged.

| Answer | Meaning |
|---|---|
| 201 | taken |
| 404, 410 | the address is gone; forget it |
| 413 | more than 4096 bytes, or more than 2900 for a phone that uses Google push (its own limit) |
| 415 | not `aes128gcm` |
| 503 | the phone can't be reached now; try later |

## For the phone

`/api/v1`, `Authorization: Bearer <access token>` of a session of the app `push`. No API keys, no cookies.

| | |
|---|---|
| `POST /phone {installationId, push?}` | this phone and how to reach it (docs/SHARED.md §5) → `{addresses, firebaseProject, pushTransports}`. At every start, daily, and when it changes. |
| `DELETE /phone` | signing out; its addresses go |
| `GET /push/socket` | the socket |
| `PUT /wake {at}` | when the phone's next alarm is due (epoch ms, `null` for none). It gets a `kind=sync` push then, for a phone that dropped the alarm; by an alarm of its Durable Object, so no cron |
| `POST /test` | sends this phone a notice; 503 when it can't be reached |
| `POST /addresses` → `{id}`, `DELETE /addresses/:id` | an app's address |
| `PUT /firebase` (the service-account JSON) → `{firebaseProject}`, `DELETE /firebase` | the person's own Firebase. Tried with Google first, stored sealed with `SEALING_KEY`, never given out again. |

To the phone: `{kind:"web", to:<address>, body:<base64url>}`, `{kind:"sync"}` (look at the alarms) and notices (`signed-out`, `test`).

## On the phone (`android/apps/cloud`)

- `ReceivedApps`: which apps, with which addresses. An app that asks before Coco Cloud is set up, or offline, gets its address as
  soon as there is one; after a new sign-in every app gets a new one by itself.
- A message is broadcast to its app, and that app counts as in use for five seconds, so that it may fetch and show something.
- Two builds: `foss` without Google code, and `full`, which can use Google push.

## Google push with your own Firebase

Only in the `full` build, and optional. In Coco Cloud under **Google push with your Firebase**:

1. At <https://console.firebase.google.com> create a project (free, no analytics needed) and add an Android app named
   `com.cocoparrot.cloud`. Download `google-services.json`.
2. Project settings → Service accounts → **Generate new private key**. This file is a password: delete it from the phone when done.
3. **Choose files**, and pick both. It then uses Google push; "Always connected" can be chosen again at any time.
