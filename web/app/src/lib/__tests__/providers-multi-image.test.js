// @ts-check
import { test } from "node:test";
import assert from "node:assert/strict";
import {
  messageImages,
  openAiMessages,
} from "../ai/providers.js";

const imgA = { mimeType: "image/jpeg", base64: "aaa" };
const imgB = { mimeType: "image/png", base64: "bbb" };

test("messageImages_prefersImagesArrayOverSingular", () => {
  assert.deepEqual(messageImages({ role: "user", images: [imgA, imgB], image: imgA }), [imgA, imgB]);
  assert.deepEqual(messageImages({ role: "user", image: imgA }), [imgA]);
  assert.deepEqual(messageImages({ role: "user", text: "hi" }), []);
});



// Codeberg #115: gemini-3 thoughtSignature must survive the normalized
// assistant tool-call turn and be re-emitted on the follow-up request.


test("openAiMessages_emitsOneImageUrlPerImage", () => {
  const [mapped] = openAiMessages({ role: "user", text: "estimate", images: [imgA, imgB] });
  assert.equal(mapped.content.length, 3);
  assert.equal(mapped.content[0].type, "text");
  assert.equal(mapped.content[1].type, "image_url");
  assert.match(mapped.content[1].image_url.url, /^data:image\/jpeg;base64,aaa$/);
  assert.match(mapped.content[2].image_url.url, /^data:image\/png;base64,bbb$/);
});
