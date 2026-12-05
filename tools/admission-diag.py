from pathlib import Path
p=next(Path("app").rglob("NativeAdmissionTest.kt"))
s=p.read_text()
a='assertTrue(withTimeout(DECODE_TIMEOUT_MS) { visible.await() } is Outcome.Ok)'
assert a in s
s=s.replace(a,'''val outcome = withTimeout(DECODE_TIMEOUT_MS) { visible.await() }
                        assertTrue("visible=$outcome workerEntries=" + policy.calls.get(), outcome is Outcome.Ok)''')
a='    private class HeldWorkerPolicy'
s=s.replace(a,'''    @Test
    fun fixedAdmissionSeries() {
        val errors = mutableListOf<String>()
        repeat(40) { index ->
            try {
                cancelledWorkerUnderReducedCapacitySkipsPrefetchAndRecoversVisibleDecode()
            } catch (e: Exception) {
                errors.add("$index " + e.toString())
            } catch (e: AssertionError) {
                errors.add("$index " + e.toString())
            }
        }
        android.util.Log.i("AdmissionProbe", "n=40 failures=" + errors.size + " details=" + errors)
        assertTrue(errors.toString(), errors.isEmpty())
    }

'''+a)
p.write_text(s)
p=next(Path("engine").rglob("NativeThumbnailProvider.kt"));s=p.read_text()
for t in ("IOException","IllegalArgumentException","OperationCanceledException","SecurityException"):
 s=s.replace('catch (_: '+t+') {','catch (cause: '+t+') {\n            android.util.Log.w("AdmissionProbe", "platform thumbnail failure", cause)')
p.write_text(s)
