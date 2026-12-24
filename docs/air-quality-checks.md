# Air quality checks per sensor model

**Scope:** which particle readings the app flags or notes, why, the sources, and what nobody has shown yet.
**Code:** `family/air/` `QcRules` and `AirQc` (Plantower), `SensirionQc` (SEN63C and SPS30), `QcFlags` (the bits), `LiveQc` (the live value), `ui/designsystem/` `QcFlagLine` (the words).
**Related:** [history-pipeline.md](history-pipeline.md#stored-row-checks-91) (how flags are stored), [architecture.md](architecture.md) (the live check).

## Rules

The rules go by the sensor model, `opensensor:procedure` in the template. They are the same on every board.
Raw data never changes. A flag takes a row out of the clean average only. A note keeps the row everywhere.

| Bit | Name | PMSA003, PMS5003T | SEN63C | SPS30 | Effect |
| --- | --- | --- | --- | --- | --- |
| 1 | `PM25_ABOVE_PM10` | yes | yes | yes | flag |
| 2 | `FLATLINE` | yes | no | no | flag |
| 4 | `SPIKE` | yes | no | no | flag |
| 8 | `HIGH_HUMIDITY` | PMS5003T only, above 85 percent | no | no | flag |
| 16 | `FAN_SPEED` | no such register | yes | yes, firmware 2.2 or newer | flag |
| 32 | `HUMIDITY_ABOVE_RECOMMENDED` | no | above 80 percent | no humidity of its own | note |

- A bit keeps its meaning forever. A new rule takes the next free bit.
- The PMSA003 measures no humidity, so the humidity rule never runs for it.
- A model that is not in the table has no rules. It keeps every row and shows no quality line.
- 0 means that the rules with their inputs found nothing. The app never says that a reading passed.
- The live value has no status register, so the fan rule runs on stored rows only.

```mermaid
flowchart LR
  T[Template] -->|procedure| M{Sensor model}
  M -->|pmsa003, pms5003t| P[QcRules]
  M -->|sen63c, sps30| S[SensirionQc]
  M -->|other| N[No rules, no line]
  P --> F[Flags of that sensor only]
  S --> F
  S --> H[Humidity note, row stays]
```

## Why

**PM2.5 above PM10.** PM10 includes PM2.5, so PM2.5 should be the lower one [1]. The rule allows 1 µg/m³,
the resolution of a Plantower value [2].

**Spike, Plantower.** The manual gives a consistency of ±10 µg/m³ up to 100 µg/m³ and ±10 percent above [2]. So a
spike differs from both neighbours by more than 20 µg/m³ and more than 20 percent, while the particle counts of
the same rows stay almost still.

**Fan speed.** Both Sensirion sensors set bit 21 of their status register when the fan is off its target
speed. The SEN6x datasheet says more than 10 percent off, and that the particle values might be wrong [3].
The SPS30 has the same bit [4]. The app finds it by the name `fan-speed-warning` in the template. The
firmware already leaves out the particle values of a row with a sensor error bit. It stores the warning only.

**SPS30 firmware before 2.2.** It has no status register, so `sps30_flags` is null. The fan rule does
not run then. That is not a pass, and the app does not show it as one.

**Humidity, SEN63C.** Sensirion recommends 20 to 80 percent for both sensors [3, 4]. Outside that range the
precision may be lower. That does not make a value wrong, so it is a note. Studies do not agree on the
SPS30. One preprint finds an error that grows with humidity [6], one study finds good results only below
60 percent [7], and one preprint finds no clear trend [8]. None gives a limit to remove rows by.

**Humidity, Plantower.** These sensors read too high in humid air. One study of a PMS1003 sees it above about
75 percent [5].

**No stuck and no spike rule for Sensirion.** The Plantower rules compare the mass with the particle
counts of the same row. No source and no real data support such a limit for the SEN63C or SPS30.

## Limits

- We found no field study of the SEN63C.
- We found no published humidity limit for flagging SPS30 or SEN6x rows.
- We found no published stuck or spike limit for these sensors. The EPA guide speaks of hours, with three
  hours as an example [1].
- The 30 equal rows and the 85 percent of the Plantower rules have no source. They are choices of this project.
- The PMS5003 manual [2] is not a document about the PMSA003 or the PMS5003T.
- The Sensirion rules are tested with made rows only. No real SEN63C rows were at hand. The request for a read
  only copy is in [firmware issue 292](https://github.com/walkthru-earth/opensensor-space-firmware/issues/292#issuecomment-7936997592).

## Sources

Pages are PDF pages.

1. US EPA, Enhanced Air Sensor Guidebook, EPA/600/R-22/213, September 2022, page 96 (printed 82).
2. Plantower, PMS5003 series data manual V2.3, page 3.
3. Sensirion, SEN6x datasheet 1.0, October 2026, page 5 (precision), page 11 table 10 (humidity), page 17 (fan warning).
4. Sensirion, SPS30 datasheet 2.0, June 2023, page 2 (precision), page 3 (humidity), page 7 (status register).
5. Jayaratne et al., 2018, Atmospheric Measurement Techniques 11, 4883, page 1. A PMS1003.
6. arXiv 2504.06615v1, page 7. SPS30 in Delhi. A preprint.
7. University of Surrey, 2025, IOP. SPS30. Only the abstract was read.
8. EGUsphere 2026-2537 v4, page 18. SEN55 and SPS30. A preprint.
