import type { ApiSpec, Operation, ParamDoc } from "./spec";
import { bodyText, typeLabel } from "./examples";
import { buildRequest, initialForm, snippet } from "./request";

/** A table cell: one line, with the pipe character escaped. */
function cell(text: string): string {
  return text.replace(/\|/g, "\\|").replace(/\s+/g, " ").trim() || "—";
}

function paramTable(title: string, params: ParamDoc[], lines: string[]) {
  if (params.length === 0) return;
  lines.push(`## ${title}`, "", "| Name | Type | Required | Description |", "| --- | --- | --- | --- |");
  for (const p of params) lines.push(`| \`${p.name}\` | ${cell(typeLabel(p.type))} | ${p.required ? "yes" : "no"} | ${cell(p.description)} |`);
  lines.push("");
}

/**
 * One endpoint as Markdown: the summary, the authentication, the parameters, the body, the responses and a curl example.
 * It is what the "Copy as Markdown" button puts on the clipboard, ready to paste into a ticket, a chat or a prompt.
 */
export function operationMarkdown(op: Operation, schemas: ApiSpec["schemas"], server: string): string {
  const lines: string[] = [`# ${op.summary || op.name}`, "", `\`${op.method} ${op.path}\``, ""];
  if (op.deprecated) lines.push("> **Deprecated.**", "");
  if (op.description) lines.push(op.description.trim(), "");
  lines.push(
    op.secured
      ? op.roles.length > 0
        ? `Needs a bearer token with the role ${op.roles.join(" or ")}.`
        : "Needs a bearer token."
      : "No authentication needed.",
    "",
  );
  paramTable("Path parameters", op.params.filter((p) => p.in === "path"), lines);
  paramTable("Query parameters", op.params.filter((p) => p.in === "query"), lines);
  paramTable("Headers", op.params.filter((p) => p.in === "header"), lines);
  if (op.body) {
    lines.push("## Request body", "", `Content type \`application/json\`, type ${typeLabel(op.body.type)}.`, "");
    if (op.body.description) lines.push(op.body.description.trim(), "");
  }
  if (op.responses.length > 0) {
    lines.push("## Responses", "");
    for (const r of op.responses) lines.push(`- **${r.status}** ${r.description}${r.type ? ` (${typeLabel(r.type)})` : ""}`);
    lines.push("");
  }
  const form = { ...initialForm(op, schemas, bodyText(op, schemas)), sendToken: false };
  lines.push("## Example", "", "```bash", snippet("curl", buildRequest(op, form, server, "")), "```", "");
  return lines.join("\n");
}
