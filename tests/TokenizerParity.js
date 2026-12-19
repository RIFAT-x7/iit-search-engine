const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const { tokens } = require("../web/highlight.js");
const inputs = ["Java 25", "\u09ac\u09be\u0982\u09b2\u09beJAVA",
    "\u09dc \u09a1\u09bc", "\u09be A\u0301", "\u09e7\u09e8 12",
    "\u0995\u09cd\u200d\u09b7", "\u09a1\u09bc\u09cd\u200c\u0995",
    "\u0995\u09cd\u200d\u200c\u09b7", "\u0130 java", "CAFE\u0301", "\u039f\u03a3'\u0391",
    "\u039f\u03a3 \u0391", "\u0130 \u039f\u03a3'\u0391 Cafe\u0301 \ud801\udc00",
    "\u09dc\u09cd\u200c\u0995 \u0995\u09cd\u200d\u09dc"];
const java = process.argv[2];
const classes = process.argv[3];
const actual = execFileSync(java, ["-Dfile.encoding=UTF-8", "-cp", classes, "TokenizerParity"], { encoding: "utf8" })
    .trimEnd().split(/\r?\n/);
assert.equal(actual.length, inputs.length);
for (let i = 0; i < inputs.length; i++) {
    assert.equal(tokens(inputs[i]).map(token => token.term).join("|"), actual[i], "input " + i);
}
console.log("Tokenizer parity: " + inputs.length + " passed, 0 failed");
