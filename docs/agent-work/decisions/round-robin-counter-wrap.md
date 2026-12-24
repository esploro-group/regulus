# Round-robin counter wrap: `Math.floorMod` and a package-private test hook (#292)

`LlmRouter`'s `ROUND_ROBIN` strategy computed its starting index with
`roundRobinIndex.getAndIncrement() % available.size()`. The `AtomicInteger`
counter is never reset, so after 2,147,483,647 calls it wraps to
`Integer.MIN_VALUE`; Java's `%` keeps the sign of the dividend, the index turns
negative, and `available.get(negative)` throws `ArrayIndexOutOfBoundsException`
on most later calls (precisely, on every call whose counter value is not an
exact multiple of the provider count — for three providers, two of every three
post-wrap calls).

## Decision: `Math.floorMod` for the starting index

The starting index is now computed with
`Math.floorMod(roundRobinIndex.getAndIncrement(), available.size())`, which
always returns a value in `0..size-1` regardless of the counter's sign.

Alternatives considered:

- **Reset the counter when it nears `Integer.MAX_VALUE`.** Adds a branch to the
  hot path and still needs a policy for what value to reset to; `floorMod`
  needs no extra state.
- **Widen the counter to `AtomicLong`.** Also works, but changes the field type
  and eventually has the same wrap question 2^32 times later; the issue asks for
  `floorMod`, which fixes the symptom for the existing `int` counter.
- **`Math.abs(counter) % size`.** Rejected: `Math.abs(Integer.MIN_VALUE)` is
  still negative, so the bug would survive.

One behaviour to be aware of: the starting index repeats once at the wrap
boundary exactly when the provider count divides `2^32 - 1` (for example 3, 5 or
17 providers, since `(2^31 - 1) - (-2^31) = 2^32 - 1`); with three providers the
provider serving the last pre-wrap call also serves the first post-wrap call.
For other provider counts the rotation continues without a repeat. Either way
the rotation itself continues correctly from then on. This is inherent to
keeping an `int` counter and is covered by an explicit test expectation.

## Decision: package-private `setRoundRobinIndex(int)` test hook

The issue asked for a package-private constructor or method so tests can set the
counter's start value without reflection. A package-private setter method was
chosen over a constructor: it is a smaller diff, keeps the single public
constructor unchanged, and is invisible outside the package, so the public API
surface does not grow.

## Decision: leave the wrap-around loop unchanged

The loop that builds the rotated provider list uses
`available.get((index + i) % available.size())`. Once the starting index is
guaranteed non-negative, `index + i` is non-negative and cannot overflow for any
realistic list size, so plain `%` remains correct there. Changing it would only
grow the diff.

## Decision: deterministic test order via `LinkedHashMap`

The rotation order comes from `providers.entrySet()` iteration order, which is
unspecified for `Map.of`. The tests build the provider map as a `LinkedHashMap`
so the expected serving sequence is exact and the test is deterministic.
