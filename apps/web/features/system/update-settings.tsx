"use client";

import { useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, Settings2 } from "lucide-react";
import { useFormatter, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { opsApi } from "@/lib/api/endpoints";
import { UPDATE_CHANNELS, type UpdateChannel, type UpdateSettings } from "@/lib/api/system-types";
import { WINDOW_MAX_MINUTES, WINDOW_MIN_MINUTES, isIanaZone, isWindowStart, parseWindowMinutes } from "@/lib/update-window";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import { ActionDialog, OPS_KEY } from "./shared";
import { WindowLines, browserZone } from "./update-shared";

const DAYS = ["1", "2", "3", "4", "5", "6", "7"] as const;
type Day = (typeof DAYS)[number];

/** Channel, weekly maintenance window (institution zone) and opt-in automatic patch updates; saved with a reason. */
export function UpdateSettingsCard({ settings }: { settings: UpdateSettings }) {
  const t = useTranslations("system.updates");
  // Lives here: the form remounts (key) when the saved settings come back.
  const [saved, setSaved] = useState(false);
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Settings2 className="size-5 text-accent" aria-hidden="true" />
          {t("settingsTitle")}
        </CardTitle>
        <CardDescription>{t("settingsDescription")}</CardDescription>
      </CardHeader>
      <CardContent>
        <SettingsForm
          key={`${settings.updatedAt ?? ""}|${settings.channel}|${settings.autoUpdate}|${settings.windowDay}|${settings.windowStart}|${settings.windowMinutes}|${settings.timeZone}`}
          settings={settings}
          saved={saved}
          setSaved={setSaved}
        />
      </CardContent>
    </Card>
  );
}

function SettingsForm({ settings, saved, setSaved }: { settings: UpdateSettings; saved: boolean; setSaved: (v: boolean) => void }) {
  const t = useTranslations("system.updates");
  const format = useFormatter();
  const instant = useInstant();
  const qc = useQueryClient();
  const switchId = useId();
  const initialChannel: UpdateChannel = settings.channel === "lts" ? "lts" : "stable";
  const [channel, setChannel] = useState<UpdateChannel>(initialChannel);
  const [auto, setAuto] = useState(settings.autoUpdate);
  const [day, setDay] = useState<Day>((DAYS as readonly string[]).includes(String(settings.windowDay)) ? (String(settings.windowDay) as Day) : "7");
  const [start, setStart] = useState(settings.windowStart);
  const [minutes, setMinutes] = useState(String(settings.windowMinutes));
  const [zone, setZone] = useState(settings.timeZone);
  const [confirm, setConfirm] = useState(false);
  const local = browserZone();

  const startOk = isWindowStart(start);
  const mins = parseWindowMinutes(minutes);
  const zoneOk = isIanaZone(zone);
  const valid = startOk && mins !== null && zoneOk;
  const dirty =
    channel !== settings.channel ||
    auto !== settings.autoUpdate ||
    Number(day) !== settings.windowDay ||
    start.trim() !== settings.windowStart ||
    (mins !== null && mins !== settings.windowMinutes) ||
    zone.trim() !== settings.timeZone;
  const touched = () => setSaved(false);
  // 2024-01-01 was a Monday: ISO day d is 1 January + (d - 1).
  const dayName = (d: Day) => format.dateTime(new Date(Date.UTC(2024, 0, Number(d))), { weekday: "long", timeZone: "UTC" });

  return (
    <>
      <form
        className="flex flex-col gap-5"
        onSubmit={(e) => {
          e.preventDefault();
          if (valid && dirty) setConfirm(true);
        }}
      >
        <div className="grid gap-5 lg:grid-cols-2">
          <FormField label={t("channelLabel")} hint={`${t(`channelHints.${channel}`)} ${t("channelChangeHint")}`} required>
            {(field) => (
              <Select<UpdateChannel>
                {...field}
                value={channel}
                onValueChange={(v) => {
                  setChannel(v);
                  touched();
                }}
                options={UPDATE_CHANNELS.map((c) => ({ value: c, label: t(`channels.${c}`) }))}
                className="max-w-72"
              />
            )}
          </FormField>
          <div className="flex items-start gap-3">
            <Switch
              id={switchId}
              checked={auto}
              onCheckedChange={(v) => {
                setAuto(v);
                touched();
              }}
              aria-describedby={`${switchId}-hint`}
            />
            <div className="flex flex-col gap-0.5">
              <Label htmlFor={switchId}>{t("autoUpdate")}</Label>
              <p id={`${switchId}-hint`} className="text-xs text-muted">
                {t("autoUpdateHint")}
              </p>
            </div>
          </div>
        </div>

        <FieldGroup legend={t("windowLegend")}>
          <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <FormField label={t("windowDay")} required>
              {(field) => (
                <Select<Day>
                  {...field}
                  value={day}
                  onValueChange={(v) => {
                    setDay(v);
                    touched();
                  }}
                  options={DAYS.map((d) => ({ value: d, label: dayName(d) }))}
                />
              )}
            </FormField>
            <FormField label={t("windowStart")} error={!startOk ? t("windowStartInvalid") : undefined} required>
              {(field) => (
                <Input
                  {...field}
                  type="time"
                  step={60}
                  value={start}
                  onChange={(e) => {
                    setStart(e.target.value);
                    touched();
                  }}
                />
              )}
            </FormField>
            <FormField
              label={t("windowMinutes")}
              hint={t("windowMinutesHint")}
              error={mins === null ? t("windowMinutesInvalid") : undefined}
              required
            >
              {(field) => (
                <Input
                  {...field}
                  type="number"
                  inputMode="numeric"
                  min={WINDOW_MIN_MINUTES}
                  max={WINDOW_MAX_MINUTES}
                  step={1}
                  value={minutes}
                  onChange={(e) => {
                    setMinutes(e.target.value);
                    touched();
                  }}
                />
              )}
            </FormField>
            <FormField label={t("timeZone")} hint={t("timeZoneHint")} error={!zoneOk ? t("timeZoneInvalid") : undefined} required>
              {(field) => (
                <Input
                  {...field}
                  value={zone}
                  autoComplete="off"
                  spellCheck={false}
                  onChange={(e) => {
                    setZone(e.target.value);
                    touched();
                  }}
                />
              )}
            </FormField>
          </div>
          {local && local !== zone.trim() && isIanaZone(local) ? (
            <div>
              <Button
                type="button"
                size="sm"
                variant="ghost"
                onClick={() => {
                  setZone(local);
                  touched();
                }}
              >
                {t("useBrowserZone", { zone: local })}
              </Button>
            </div>
          ) : null}
        </FieldGroup>

        {settings.nextWindow ? <WindowLines value={settings.nextWindow} timeZone={settings.timeZone} /> : null}
        {auto && !settings.autoUpdate ? <Callout variant="warning">{t("autoUpdateOnWarning")}</Callout> : null}

        <div className="flex flex-wrap items-center gap-3">
          <Button type="submit" size="sm" disabled={!dirty || !valid}>
            {t("save")}
          </Button>
          {saved ? (
            <p role="status" className="inline-flex items-center gap-1.5 text-sm text-success">
              <CheckCircle2 className="size-4" aria-hidden="true" />
              {t("saved")}
            </p>
          ) : null}
          {settings.updatedAt ? (
            <p className="text-xs text-muted">{t("updatedBy", { name: settings.updatedByName ?? "–", time: instant(settings.updatedAt) })}</p>
          ) : null}
        </div>
      </form>
      <ActionDialog
        open={confirm}
        onOpenChange={setConfirm}
        title={t("saveTitle")}
        description={t("saveDescription")}
        reason="required"
        confirmLabel={t("save")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          await opsApi.updateUpdateSettings({
            channel,
            autoUpdate: auto,
            windowDay: Number(day),
            windowStart: start.trim(),
            windowMinutes: mins ?? settings.windowMinutes,
            timeZone: zone.trim(),
            reason: reason ?? "",
          });
          setSaved(true);
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      >
        {auto && !settings.autoUpdate ? <Callout variant="warning">{t("autoUpdateOnWarning")}</Callout> : null}
      </ActionDialog>
    </>
  );
}
