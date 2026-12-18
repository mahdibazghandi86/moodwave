path = "app/src/main/java/com/moodwave/player/audio/AudioFeatureExtractor.kt"
s = open(path, encoding="utf-8").read()
anchor = "object HeuristicFeatures {\n"
assert anchor in s
helper = anchor + '''    private fun matchesAny(text: String, words: List<String>): Boolean = words.any { word ->
        if (word.all { it.code < 128 }) {
            Regex("(?<![a-z])" + Regex.escape(word) + "(?![a-z])").containsMatchIn(text)
        } else {
            text.contains(word)
        }
    }

'''
s = s.replace(anchor, helper, 1)
for name in ["sadWords", "happyWords", "energeticWords", "calmWords"]:
    old = "if (%s.any { all.contains(it) }) {" % name
    new = "if (matchesAny(all, %s)) {" % name
    assert old in s, old
    s = s.replace(old, new)
open(path, "w", encoding="utf-8", newline="\n").write(s)
print("patched")
