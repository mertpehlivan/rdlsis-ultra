"use client";

import { Pause, Play, ScrollText, Square, Trash2, TriangleAlert } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { opsApi, opsStreams } from "@/lib/api/endpoints";
import type { ServiceLogLine } from "@/lib/api/system-types";
import { cn } from "@/lib/utils";
import { ErrorExplanation } from "./shared";

type Status = "idle" | "connecting" | "live" | "polling" | "reconnecting" | "ended" | "error";
interface Line extends ServiceLogLine {
  key: number;
}

const FALLBACK_SERVICES = ["api", "web", "postgres", "valkey", "s3", "caddy"];
const MAX_OPTIONS = ["500", "1000", "2000", "5000"] as const;
const POLL_MS = 5000;

function lineId(l: ServiceLogLine): string {
  return `${l.ts ?? ""}|${l.stream ?? ""}|${l.line ?? ""}`;
}

function unixSeconds(ts: string | null | undefined): number | undefined {
  if (!ts) return undefined;
  const t = Date.parse(ts);
  return Number.isNaN(t) ? undefined : Math.floor(t / 1000);
}

/**
 * Live, redacted service log (SSE relay of the agent's follow stream). Resumes after a drop from the last seen
 * timestamp (`since`, de-duplicated), falls back to polling when no stream can be opened, and keeps at most
 * `max` lines. Lines are rendered as plain text only.
 */
export function LogViewer({
  services,
  service,
  onServiceChange,
}: {
  services: string[];
  service: string | null;
  onServiceChange: (s: string) => void;
}) {
  const t = useTranslations("system.logs");
  const format = useFormatter();
  const ids = { service: useId(), filter: useId(), stream: useId(), max: useId(), auto: useId() };
  const options = (services.length > 0 ? services : FALLBACK_SERVICES).map((s) => ({ value: s, label: s }));
  const selected = service ?? options[0]?.value ?? "api";

  // Mounted per service (key); opening it from a service row starts the stream at once.
  const [running, setRunning] = useState(service !== null);
  const [status, setStatus] = useState<Status>("idle");
  const [error, setError] = useState<unknown>(null);
  const [lines, setLines] = useState<Line[]>([]);
  const [paused, setPaused] = useState(false);
  const [pending, setPending] = useState(0);
  const [truncated, setTruncated] = useState(false);
  const [filter, setFilter] = useState("");
  const [stream, setStream] = useState<"all" | "stdout" | "stderr">("all");
  const [autoscroll, setAutoscroll] = useState(true);
  const [max, setMax] = useState<(typeof MAX_OPTIONS)[number]>("1000");

  const pausedRef = useRef(false);
  const maxRef = useRef(1000);
  const buffer = useRef<Line[]>([]);
  const seen = useRef<Set<string>>(new Set());
  const seenOrder = useRef<string[]>([]);
  const counter = useRef(0);
  const lastTs = useRef<string | null>(null);
  const box = useRef<HTMLDivElement>(null);

  useEffect(() => {
    pausedRef.current = paused;
    maxRef.current = Number(max);
  }, [paused, max]);

  const flush = useCallback(() => {
    const all = buffer.current;
    const limit = maxRef.current;
    if (all.length > limit) {
      buffer.current = all.slice(all.length - limit);
      setTruncated(true);
    }
    setLines(buffer.current);
    setPending(0);
  }, []);

  const add = useCallback(
    (incoming: ServiceLogLine[]) => {
      let added = 0;
      for (const l of incoming) {
        const id = lineId(l);
        if (seen.current.has(id)) continue;
        seen.current.add(id);
        seenOrder.current.push(id);
        if (seenOrder.current.length > 10_000) seen.current.delete(seenOrder.current.shift()!);
        buffer.current = [...buffer.current, { ...l, key: ++counter.current }];
        if (l.ts) lastTs.current = l.ts;
        added++;
      }
      if (added === 0) return;
      if (pausedRef.current) setPending((p) => p + added);
      else flush();
    },
    [flush],
  );

  // Connection lifecycle: SSE first; on a drop reconnect with `since`; never opened → polling fallback.
  useEffect(() => {
    if (!running) return;
    let stopped = false;
    let es: EventSource | null = null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let opened = false;
    let drops = 0;

    const poll = async () => {
      if (stopped) return;
      setStatus("polling");
      try {
        const since = unixSeconds(lastTs.current);
        const res = await opsApi.serviceLogs(selected, since ? 500 : 200, since);
        add(res.lines ?? []);
        setError(null);
      } catch (e) {
        if (stopped) return;
        setError(e);
        setStatus("error");
        return;
      }
      timer = setTimeout(() => void poll(), POLL_MS);
    };

    const connect = () => {
      if (stopped) return;
      setStatus(opened ? "reconnecting" : "connecting");
      const since = unixSeconds(lastTs.current);
      es = new EventSource(opsStreams.serviceLogs(selected, 200, since));
      es.onopen = () => {
        opened = true;
        drops = 0;
        setStatus("live");
        setError(null);
      };
      es.addEventListener("log", (ev) => {
        try {
          add([JSON.parse((ev as MessageEvent<string>).data) as ServiceLogLine]);
        } catch {
          // malformed event: skip it, the stream continues
        }
      });
      es.addEventListener("end", () => {
        // the agent closes a follow stream after 30 min: continue where it ended
        es?.close();
        timer = setTimeout(connect, 500);
      });
      es.onerror = () => {
        es?.close();
        if (stopped) return;
        if (!opened || ++drops > 5) {
          void poll();
          return;
        }
        setStatus("reconnecting");
        timer = setTimeout(connect, Math.min(1000 * 2 ** drops, 15_000));
      };
    };

    connect();
    return () => {
      stopped = true;
      es?.close();
      if (timer) clearTimeout(timer);
    };
  }, [running, selected, add]);

  useEffect(() => {
    if (!paused) flush();
  }, [paused, max, flush]);

  const visible = useMemo(() => {
    const q = filter.trim().toLocaleLowerCase();
    return lines.filter(
      (l) => (stream === "all" || l.stream === stream) && (!q || (l.line ?? "").toLocaleLowerCase().includes(q)),
    );
  }, [lines, filter, stream]);

  useEffect(() => {
    if (autoscroll && !paused && box.current) box.current.scrollTop = box.current.scrollHeight;
  }, [visible, autoscroll, paused]);

  const statusText = {
    idle: t("statusIdle"),
    connecting: t("statusConnecting"),
    live: t("statusLive"),
    polling: t("statusPolling"),
    reconnecting: t("statusReconnecting"),
    ended: t("statusEnded"),
    error: t("statusError"),
  }[running ? status : "idle"];

  const time = (ts: string | null | undefined) => {
    if (!ts) return "";
    const d = new Date(ts);
    return Number.isNaN(d.getTime()) ? ts : format.dateTime(d, { hour: "2-digit", minute: "2-digit", second: "2-digit" });
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <ScrollText className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.service}>{t("service")}</Label>
            <Select id={ids.service} value={selected} onValueChange={onServiceChange} options={options} />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.filter}>{t("filter")}</Label>
            <Input
              id={ids.filter}
              type="search"
              value={filter}
              placeholder={t("filterPlaceholder")}
              onChange={(e) => setFilter(e.target.value)}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.stream}>{t("stream")}</Label>
            <Select
              id={ids.stream}
              value={stream}
              onValueChange={setStream}
              options={[
                { value: "all", label: t("streamAll") },
                { value: "stdout", label: t("stdout") },
                { value: "stderr", label: t("stderr") },
              ]}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={ids.max}>{t("maxLines")}</Label>
            <Select id={ids.max} value={max} onValueChange={setMax} options={MAX_OPTIONS.map((m) => ({ value: m, label: m }))} />
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {running ? (
            <Button variant="secondary" size="sm" onClick={() => setRunning(false)}>
              <Square aria-hidden="true" />
              {t("stop")}
            </Button>
          ) : (
            <Button size="sm" onClick={() => setRunning(true)}>
              <Play aria-hidden="true" />
              {t("start")}
            </Button>
          )}
          <Button variant="secondary" size="sm" aria-pressed={paused} onClick={() => setPaused((p) => !p)}>
            {paused ? <Play aria-hidden="true" /> : <Pause aria-hidden="true" />}
            {paused ? t("resume") : t("pause")}
          </Button>
          <Button
            variant="ghost"
            size="sm"
            onClick={() => {
              buffer.current = [];
              setLines([]);
              setPending(0);
              setTruncated(false);
            }}
          >
            <Trash2 aria-hidden="true" />
            {t("clear")}
          </Button>
          <div className="flex items-center gap-2 ps-1">
            <Switch id={ids.auto} checked={autoscroll} onCheckedChange={setAutoscroll} />
            <Label htmlFor={ids.auto}>{t("autoscroll")}</Label>
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 text-sm" aria-live="polite">
          <p className={cn(status === "error" && running ? "text-danger" : "text-muted")}>
            <span
              className={cn(
                "me-2 inline-block size-2 rounded-full align-middle",
                running && status === "live" ? "bg-success" : running && status !== "error" ? "bg-warning" : "bg-border-strong",
              )}
              aria-hidden="true"
            />
            {statusText}
            {paused ? ` ${t("paused", { count: pending })}` : null}
          </p>
          <p className="text-muted tabular-nums">{t("shown", { shown: visible.length, total: lines.length })}</p>
        </div>
        {truncated ? <p className="text-xs text-muted">{t("truncated")}</p> : null}
        {running && status === "error" && error ? <ErrorExplanation error={error} /> : null}

        <div
          ref={box}
          role="log"
          aria-live="off"
          aria-label={t("region", { service: selected })}
          tabIndex={0}
          className="h-96 overflow-auto rounded-md border border-border bg-surface-2 p-2 font-mono text-xs leading-5"
        >
          {visible.length === 0 ? (
            <p className="p-2 text-muted">{lines.length === 0 ? t("empty") : t("noMatch")}</p>
          ) : (
            visible.map((l) => (
              <div key={l.key} className={cn("flex gap-2 whitespace-pre-wrap break-all", l.stream === "stderr" && "text-danger")}>
                <span className="shrink-0 text-muted select-none">{time(l.ts)}</span>
                {l.stream === "stderr" ? (
                  <span className="shrink-0 select-none">
                    <TriangleAlert className="inline size-3" aria-hidden="true" />
                    <span className="sr-only">{t("stderr")}</span>
                  </span>
                ) : null}
                <span>{l.line ?? ""}</span>
              </div>
            ))
          )}
        </div>
      </CardContent>
    </Card>
  );
}
