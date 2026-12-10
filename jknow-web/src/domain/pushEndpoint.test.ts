import { describe, expect, it } from "vitest";

import { pushEndpoint } from "./pushEndpoint";

describe("pushEndpoint", () => {
  it("api 来源推到 /ingest", () => {
    expect(pushEndpoint("http://localhost:1516", "abc", "api", "/dev-api")).toBe(
      "http://localhost:1516/dev-api/api/v1/sources/abc/ingest",
    );
  });

  it("statements 来源推到 /statements，不是 /ingest", () => {
    expect(pushEndpoint("http://localhost:1516", "abc", "statements", "/dev-api")).toBe(
      "http://localhost:1516/dev-api/api/v1/sources/abc/statements",
    );
  });

  it("生产前缀照带；末尾多一个斜杠不重复", () => {
    expect(pushEndpoint("https://kb.example.com", "abc", "api", "/prod-api")).toBe(
      "https://kb.example.com/prod-api/api/v1/sources/abc/ingest",
    );
    expect(pushEndpoint("http://localhost:1516", "abc", "statements", "/dev-api/")).toBe(
      "http://localhost:1516/dev-api/api/v1/sources/abc/statements",
    );
  });
});
