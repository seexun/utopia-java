import { describe, expect, it } from "vitest";

import { pushEndpoint } from "./pushEndpoint";

describe("pushEndpoint", () => {
  it("api 来源推到 /ingest", () => {
    expect(pushEndpoint("http://localhost:1516", "abc", "api")).toBe(
      "http://localhost:1516/api/v1/sources/abc/ingest",
    );
  });

  it("statements 来源推到 /statements，不是 /ingest", () => {
    expect(pushEndpoint("http://localhost:1516", "abc", "statements")).toBe(
      "http://localhost:1516/api/v1/sources/abc/statements",
    );
  });

  it("带上接口的部署前缀（前后端不同源时推过去才不是 404）", () => {
    expect(pushEndpoint("https://kb.example.com", "abc", "api", "/prod-api")).toBe(
      "https://kb.example.com/prod-api/api/v1/sources/abc/ingest",
    );
    expect(pushEndpoint("http://localhost:1516", "abc", "statements", "/dev-api/")).toBe(
      "http://localhost:1516/dev-api/api/v1/sources/abc/statements",
    );
  });

  it("前缀缺省或为空串时与同源形态一致", () => {
    expect(pushEndpoint("http://localhost:1516", "abc", "api", "")).toBe(
      pushEndpoint("http://localhost:1516", "abc", "api"),
    );
  });
});
