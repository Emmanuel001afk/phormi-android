# Disposable email

## What this feature is, and what it is not

A disposable inbox has one job: hand a stranger an address, receive one message, take a
**verification code** out of it, and throw the address away. Everything here is built around that
actually happening.

It is not a mail client. There is no sending, no folders, no search, no IMAP. Attachments are named
and sized but not downloaded, because a verification code does not have an attachment.

**Mail goes through the service, not through Phormi.** Phormi is a client. The provider can read
every message in the inbox it issued, and so in principle can anyone who guesses the address. That
is inherent to disposable mail and is said on the screen rather than in here only: never use it for
anything you would not say aloud.

Phormi mints no `@gmail.com` addresses and does not route around a site's domain blocklist. Those
services exist, but a browser shipping one would be shipping a tool whose purpose is defeating
other services' anti-abuse controls.

## Providers

| Provider | Setup | Auth | Notes |
| --- | --- | --- | --- |
| **Mail.tm** | none | account + password → bearer token | tried first |
| **Mail.gw** | none | same | tried second, automatically |
| **Your own MailTub server** | you run it | `X-API-Key` | advanced; hidden behind a toggle |

Mail.tm and Mail.gw are the same API served over two different domain pools. That is what makes the
pair worth having: when one is refusing signups, rate-limiting, or has run out of free domains, the
other usually has not. Providers are tried in order and **every refusal is kept**, so a success on
the second one reports what the first one said instead of hiding it.

The self-hosted path has **no default address**. It used to be pre-filled with
`http://localhost:8080`, which on a phone is the phone - nothing was listening there, the app's own
localhost server had been deleted, and the first tap produced a socket error instead of an
explanation. An empty field now means "not configured", and the screen says so.

## The API contract, as the implementations actually behave

Written down because the prose documentation and the server disagree, and because the previous
build read field names that do not exist.

```
GET    /domains                          -> {"hydra:member":[{"domain","isActive","isPrivate"}], "hydra:totalItems"}
POST   /accounts      {address,password} -> 201 {"id","address","quota","used","isDisabled","isDeleted","createdAt"}
POST   /token         {address,password} -> 200 {"id","token"}
GET    /me                               -> the account object
GET    /messages?page=1                  -> {"hydra:member":[summaries], "hydra:view":{"hydra:next"}}
GET    /messages/{id}                    -> full message: text, html, attachments
DELETE /accounts/{id}                    -> 204
```

Four details that decide whether the inbox shows anything at all:

1. **Collections are JSON-LD.** The array is under `hydra:member`, beside `hydra:totalItems` and a
   `hydra:view` of page links - not at the top level, and not under `messages`. Three of the four
   published clients for this API unwrap `hydra:member`; a fourth treats the response as a bare
   array, and the service's own prose documentation claims the message list is a bare array when the
   handler returns an envelope. Phormi accepts **both shapes**, plus the `emails` envelope the
   self-hosted server uses, rather than betting on one reading of a service it does not control.
2. **A sender is an object**, `{"address":…,"name":…}`, and recipients are an *array* of them.
   `optString("from")` on an object does not return `""` - it returns the object's own JSON text, so
   the old code would have printed `From: {"address":"noreply@…","name":"GitHub"}` verbatim. An
   explicit JSON null is worse again, arriving as the four characters `null`. Both are handled.
3. **The list carries no body**, only an `intro`. The code is never in it. Each message costs a
   second request to `/messages/{id}`, which is capped at five bodies per refresh, unread first.
4. **`html` is an array of fragments**, not a string. Reading only one shape is how a body goes
   missing while the request that carried it returns 200.

The self-hosted server uses none of these shapes: it wraps its list in `emails`, puts the body in
`bodyText` and the timestamp in `receivedAt`. One tolerant reader serves both, because the previous
build looked for `text`/`body` and `date`/`createdAt` - four keys that exist in neither API - and so
rendered From, Subject, a blank date and no body at all.

Domains are filtered to `isActive && !isPrivate` **before** an address is invented. Signing up on a
retired or staff-only domain is refused by the service, and a pool that has run dry is reported as
"No usable domains right now" rather than retried into a rate limit.

## The verification code

`PhormiDisposableEmailPolicy.verificationCode()` offers the number at the top of the screen with a
Copy button, because reading one short number out of a long message is the entire reason the screen
is open.

It is deliberately conservative. A candidate is a run of 4-8 digits that is not part of a longer
number, and it only counts when a code word (`code`, `otp`, `passcode`, `pin`, `verification`,
`one-time`, `security number`, `activation`) appears within 60 characters - or when it stands alone
on its own line as exactly six digits. Anything near `invoice`, `order`, `phone`, `address`, `year`,
`price` or `total` is rejected, and URLs are stripped first so digits inside a confirmation link are
not mistaken for a code. A strong keyword outranks nearby noise, but not the reverse: "order #9931
confirmation" is an order number.

**Guessing a wrong number is worse than showing the message**, because the user pastes it into a
form and blames the code rather than the guess. When nothing qualifies the screen shows no code box
at all and the user reads the message.

The dot rule matters more than it looks: excluding every trailing dot - the obvious first attempt -
silently rejected most real codes, because services put a full stop after them. A dot only
disqualifies a run when another digit follows it.

## What the screen says

Three lines, each answering a different question, and none of them able to invent an answer:

- **the mailbox** - address, which service issued it, how long ago, and whether it is stale.
- **the inbox** - how many messages, how many unread, how much was read, and `showing 5 of 30` when
  the bodies were capped.
- **the code** - only when one was found with enough confidence to paste into a form.

### Liveness is asked, not stored

A disposable mailbox is deleted by the service on its own schedule, so a record in preferences is a
claim about the past. The old build stored `expiresAt = now + 30 days` no matter which TTL was
requested, which meant the local record outlived the real mailbox by weeks: reopening the app showed
an address the server had already deleted and a `404` in the inbox pane, and the cleanup that only
ran at `expiresAt <= now` never ran at all.

Now `PhormiDisposableEmailEngine.alive()` asks the service (`GET /me`, or the mailbox endpoint when
self-hosted), and the store records `lastCheckedAt` and `wasAlive` - the time Phormi last asked and
what it was told. An unreachable service answers "not confirmed", **never "yes"**.

`wasAlive = false` is rendered as "the service did not confirm it N ago when Phormi last looked",
not as "was deleted". Those are different claims and Phormi only has evidence for the first.

### The selection is stored state

Which mailbox is current comes from `PhormiDisposableEmailStore.selected()`. It used to come from
matching the status TextView against stored addresses - and that same view displayed "Creating
mailbox…", "Create failed: …" and "No mailbox selected", so after any failure both Refresh and
Delete matched nothing and returned without a word. No toast, no message, no way to tell they had
run.

Every stored mailbox is reachable from a selector, capped at 25 records. Before, only the newest
was: the rest were invisible and undeletable, and accumulated for thirty days each.

### Refusals

Each failure is its own case with its own next move, because they genuinely differ:

| Case | Next move |
| --- | --- |
| unreachable, or 5xx | try the next provider |
| no usable domains | try the next provider |
| address already taken (422) | generate a different address, up to three times |
| rate limited (429) | wait, and say so |
| session expired (401/403) | re-authenticate once, silently |
| mailbox gone (404) | mark it unconfirmed and say the service deleted it |

The service's own explanation is surfaced when it publishes one - `hydra:description`, `detail`,
`message`, `error`, or the first entry of a `violations` array - so the user reads "address already
used" rather than "HTTP 422". Every message names the provider that produced it.

## Credentials

The public services need no API key. What exists is a per-mailbox password that Phormi generates,
which can read that one throwaway inbox and nothing else - not the user's identity, not any other
account.

It is kept in app-private `SharedPreferences`. `allowBackup` is false for this application and the
data-extraction rules exclude it. It is never logged, never toasted, never placed in an error
message, and `Record.redacted()` exists so a record can be handed to anything that might display it
with the credentials removed.

That is a deliberate proportionality judgement, not an oversight. The credential this screen used to
store was a **long-lived API key for a whole mail server** in plaintext - a different thing with a
different blast radius - and it is now only ever supplied by someone who runs that server
themselves, behind the advanced toggle.

Two rules apply to any server the user does supply:

- **A public unencrypted address is refused at save time**, with the reason. Only `https://`,
  loopback, `.local`, and the private ranges (`10.x`, `192.168.x`, `172.16-31.x`) may carry a
  credential. `network_security_config` permits cleartext globally, so this check is the only thing
  standing between a mailbox password and the open wire.
- **Redirects are not followed** while a credential is attached, so a bearer token cannot be
  replayed at a host Phormi did not choose.

## Structure

| File | Role |
| --- | --- |
| `PhormiDisposableEmailPolicy.kt` | pure Kotlin: parsing, wording, failure classification, code extraction, provider order. No Android, no network - so it is testable. |
| `PhormiDisposableEmailEngine.kt` | moves bytes and chooses the next move: both API families, token caching and re-auth, failover. |
| `PhormiDisposableEmailStore.kt` | accounts, the selection, liveness timestamps, migration off the retired records. |
| `PhormiDisposableEmailActivity.kt` | renders from stored state; opens no sockets and parses no JSON. |

`PhormiDisposableEmailCompat.kt` is deleted. It was a `setBusy()` helper that reached into the
activity's own private field with `getDeclaredField("current")` - same module, same package, no
compat reason. It worked only because `isMinifyEnabled = false` and the repo has no ProGuard rules;
turning minification on would have renamed the field and made it a permanent silent no-op, so
"Creating mailbox…" would never appear and the button would look dead for up to ten seconds.

Requests run on one daemon-thread executor with a generation counter, so a slow result cannot be
published over a newer one, and the executor is shut down in `onDestroy`.

## Not used

The services publish a Mercure stream (`https://mercure.mail.tm/.well-known/mercure?topic=/accounts/{id}`)
for real-time delivery. Phormi polls on Refresh instead. A long-lived SSE connection from a browser
app is a background-network and battery commitment that a screen the user is actively looking at
does not need, and a manual refresh is a thing the user can see happen. It is a reasonable future
addition, not an omission that was overlooked.

## Validation

```bash
python3 tools/audit_disposable_email.py   # the field names, the selection, the credential rules
python3 tools/audit_project.py            # no plain-HTTP endpoints in main sources
gradle testDebugUnitTest                  # PhormiDisposableEmailPolicyTest (51 tests)
```

The policy tests run against the **real** `org.json` implementation, added as a
`testImplementation` dependency. That is not optional: 33 main sources already use `org.json`, but
on a plain JVM unit test the `android.jar` copy is a stub that throws `not mocked`, so every JSON
assertion here would otherwise be testing nothing. The APK still uses the platform's copy.

The audits check source with comments stripped, so a docstring quoting a retired shape is not
mistaken for the shape. Note the strip must not eat `//` inside a string literal - every URL starts
with one, and doing it naively silently disables any check that looks for one.
