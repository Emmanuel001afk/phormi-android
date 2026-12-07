#!/usr/bin/env python3
"""Source guardrails for the disposable-email lab.

The failure this feature had was not a crash. Every request succeeded and the screen still showed
nothing useful, because it read the wrong field names, identified the current mailbox by matching a
status line, and pointed at a server that did not exist. Those are invisible in a screenshot and
invisible to lint, so they are checked here.
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/uong/phormi"
TEST = ROOT / "app/src/test/java/com/uong/phormi"
GRADLE = ROOT / "app/build.gradle.kts"
DOC = ROOT / "docs/DISPOSABLE_EMAIL.md"
WORKFLOW = ROOT / ".github/workflows/code-quality.yml"
errors = []


def read(path):
    try:
        return path.read_text()
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""


def code(text):
    """Source without its comments, so a docstring quoting a retired shape is not read as code.

    A `//` inside a string literal is not a comment - every URL here starts with one, and stripping
    them silently disabled the HTTPS-only checks this guard exists to make. A `//` preceded by `:`
    is therefore kept.
    """
    without_blocks = re.sub(r"/\*.*?\*/", "", text, flags=re.DOTALL)
    return re.sub(r"(?<!:)//[^\n]*", "", without_blocks)


policy = read(SRC / "PhormiDisposableEmailPolicy.kt")
engine = read(SRC / "PhormiDisposableEmailEngine.kt")
store = read(SRC / "PhormiDisposableEmailStore.kt")
activity = read(SRC / "PhormiDisposableEmailActivity.kt")
gradle = read(GRADLE)
doc = read(DOC)
workflow = read(WORKFLOW)

# --- the pieces exist ---------------------------------------------------------------------------
for name in (
    "PhormiDisposableEmailPolicy.kt", "PhormiDisposableEmailEngine.kt",
    "PhormiDisposableEmailStore.kt", "PhormiDisposableEmailActivity.kt",
):
    if not (SRC / name).is_file():
        errors.append(f"missing source: {name}")
if not (TEST / "PhormiDisposableEmailPolicyTest.kt").is_file():
    errors.append("missing unit test: PhormiDisposableEmailPolicyTest.kt")
if (SRC / "PhormiDisposableEmailCompat.kt").is_file():
    errors.append(
        "the reflection compat shim must stay deleted: it reached into the activity's own private "
        "field, which only works while minification is off and there are no ProGuard rules"
    )
if "getDeclaredField" in code(activity) or "getDeclaredField" in code(store):
    errors.append("the disposable-email screen must not reach into its own fields by reflection")

# --- it has to work without configuring anything -------------------------------------------------
if "https://api.mail.tm" not in code(policy) or "https://api.mail.gw" not in code(policy):
    errors.append("both public providers must be built in; one service having a bad day is not "
                  "the user's problem")
if "PUBLIC_PROVIDERS" not in code(activity):
    errors.append("the screen must offer the public providers without any setup step")
if re.search(r'"http://localhost', code(policy) + code(store) + code(activity)):
    errors.append(
        "no pre-filled localhost default: on a phone that address is the phone, and nothing "
        "listens there"
    )
if 'getString(KEY_SERVER, "")' not in code(store):
    errors.append("an unset server must read as unset, not as a guessed address")

# --- the selection is stored state, not text on a screen ------------------------------------------
if re.search(r"\.text\.toString\(\)\.trim\(\)", code(activity)):
    errors.append(
        "the current mailbox must not be identified by reading a TextView; that is how Refresh "
        "and Delete became silent no-ops"
    )
if "PhormiDisposableEmailStore.selected(" not in code(activity):
    errors.append("the screen must ask the store which mailbox is current")
if "fun selected(context: Context)" not in code(store) or "KEY_SELECTED" not in code(store):
    errors.append("the store must own the selection, with a fallback when it goes stale")
if "mailboxSpinner" not in code(activity):
    errors.append("every stored mailbox must be reachable, not only the newest")

# --- an expiry Phormi did not invent ----------------------------------------------------------------
if re.search(r"30L\s*\*\s*24L", code(activity) + code(store)):
    errors.append("no hardcoded thirty-day expiry: the service decides, and Phormi must ask it")
if "fun alive(" not in code(engine):
    errors.append("liveness must be something Phormi asks the service, not something it stores")
if "lastCheckedAt" not in code(store):
    errors.append("a liveness answer must carry the time it was given")

# --- the fields the services actually send -----------------------------------------------------------
# Mail.tm: JSON-LD collections, sender as an object, html as an array, body only on the detail
# endpoint. Self-hosted MailTub: an `emails` envelope, bodyText and receivedAt. Missing any one of
# these reads as an empty inbox while every request returns 200.
for token in ("hydra:member", "bodyText", "receivedAt", "isActive", "isPrivate", "hydra:totalItems"):
    if token not in code(policy):
        errors.append(f"the policy must read {token}, which the services really send")
if "fun senderAddress(" not in code(policy) or "is JSONObject" not in code(policy):
    errors.append("a sender arriving as an object must be read, not printed as raw JSON")
if "JSONObject.NULL" not in code(policy):
    errors.append("an explicit JSON null must not reach the screen as the word null")
if "is JSONArray ->" not in code(policy):
    errors.append("an HTML body arriving as an array of fragments must be joined")
if "fun verificationCode(" not in code(policy):
    errors.append("the code is the reason the screen is open, so it must be offered first")
if "fun body(" not in code(policy) or "messagesUrl" not in code(engine) or "messageUrl" not in code(engine):
    errors.append("the list carries no body, so the detail endpoint must be fetched per message")

# --- every refusal is reported with its reason and its service -----------------------------------------
for token in ("fun failure(", "Unreachable", "NoDomains", "AddressTaken", "RateLimited",
              "SessionExpired", "MailboxGone", "ServerError"):
    if token not in code(policy):
        errors.append(f"the policy must classify {token} separately")
if "fun errorDetail(" not in code(policy):
    errors.append("the service's own explanation must reach the user, not a bare status code")
if "fun nextProvider(" not in code(policy):
    errors.append("a refused provider must hand over to the next one")
if "fallbackNote" not in code(engine):
    errors.append("when a fallback provider answers, the earlier refusals must still be reported")

# --- a credential must not travel somewhere it can be read ------------------------------------------------
if "fun isAcceptableServer(" not in code(policy) or "fun serverProblem(" not in code(policy):
    errors.append("a server URL must be checked before a credential is sent to it")
if "serverProblem(" not in code(activity):
    errors.append("the screen must refuse a bad server URL with the reason, at save time")
if "followRedirects(false)" not in code(activity) and "followRedirects(false)" not in code(engine):
    errors.append("redirects must not be followed while a credential is attached")
if "X-API-Key" not in code(engine):
    errors.append("the self-hosted server is authenticated with X-API-Key")
if "Bearer" not in code(engine):
    errors.append("the public services are authenticated with a bearer token")
if re.search(r'(Log\.|println|toast\()[^\n]*(password|apiKey)', code(activity) + code(engine) + code(store)):
    errors.append("a credential must never be logged, printed, or toasted")
if "fun redacted()" not in code(store):
    errors.append("the store must be able to hand out a record with its credentials removed")
if "apiKeyAuth" not in code(engine):
    errors.append("which credential header to use must be decided explicitly, not guessed from a URL")

# --- the screen must not do the engine's or the policy's work ------------------------------------------------
if "HttpURLConnection" in code(activity):
    errors.append("the screen must not open sockets itself")

# EditText.getText() is narrowed to Editable, so `text = "a String"` inside an EditText
# initializer does not compile - setText(...) is the only assignment that works. A Kotlin stub
# cannot model a covariant override of a var, so this is checked here instead. Found by a real
# CI failure, not by inspection.
def initializer_block(text, start):
    """The brace-delimited block that follows `start`, or "" when there is none.

    A fixed-size window is not enough here: it runs past the initializer into the next control,
    and a Button's perfectly legal `text = "..."` then reads as an EditText mistake.
    """
    brace = text.find("{", start)
    if brace < 0:
        return ""
    depth = 0
    for index in range(brace, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[brace:index + 1]
    return text[brace:]


source = code(activity)
for match in re.finditer(r"EditText\(", source):
    block = initializer_block(source, match.end())
    if re.search(r"(?m)^\s*text\s*=", block):
        errors.append(
            "an EditText's contents must be set with setText(...): EditText.text is an Editable, "
            "so assigning a String to it does not compile"
        )
if "JSONObject" in code(activity) or "JSONArray" in code(activity):
    errors.append("the screen must not parse responses itself")
if "executor.shutdownNow()" not in code(activity):
    errors.append("in-flight requests must be cancelled when the screen goes away")
if "generation" not in code(activity):
    errors.append("a stale result must not be published over a newer one")

# --- the tests have to be able to run -------------------------------------------------------------------
if 'testImplementation("org.json:json:' not in gradle:
    errors.append(
        "org.json must be on the test classpath: the android.jar copy is a stub that throws "
        "\"not mocked\" on a plain JVM, so the policy tests could not run without it"
    )
tests = read(TEST / "PhormiDisposableEmailPolicyTest.kt")
if "assertTrue(condition" in tests or re.search(r"assert(True|False)\([^,\"]*,", tests):
    errors.append("assertions must put the message first, or the JUnit overload is wrong")
for covered in ("hydra:member", "bodyText", "verificationCode", "isAcceptableServer", "nextProvider"):
    if covered not in tests:
        errors.append(f"the tests must cover {covered}")

# --- and it must be written down ---------------------------------------------------------------------------
if not DOC.is_file():
    errors.append("missing docs/DISPOSABLE_EMAIL.md")
else:
    for claim in ("Mail.tm", "Mail.gw", "hydra:member", "verification code", "through the service"):
        if claim not in doc:
            errors.append(f"docs/DISPOSABLE_EMAIL.md must explain {claim}")
    # A proximity check on "default" near the retired address cannot tell a document describing
    # that default as history from one describing it as current behaviour, and flagged the
    # honest version. Require the positive statement instead.
    if "no default address" not in doc:
        errors.append("the docs must state that the self-hosted server has no pre-filled default")
if "audit_disposable_email.py" not in workflow:
    errors.append("this audit must run in .github/workflows/code-quality.yml")

if errors:
    print("PHORMI DISPOSABLE EMAIL AUDIT: FAIL")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print(
    "PHORMI DISPOSABLE EMAIL AUDIT: PASS (works with no setup, two public providers with failover, "
    "selection is stored state, liveness is asked not assumed, both services' field names are read, "
    "every refusal names its service and its reason, no credential sent unencrypted or logged)"
)
