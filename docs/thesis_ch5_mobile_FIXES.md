# Modificările din ultima rundă — de aplicat pe secțiunea „The Phone Application"

Șase schimbări, în ordinea în care apar în document. Fragmentele LaTeX sunt gata de
copiat. (Fișierul `thesis_ch5_mobile.tex` le conține deja pe toate — folosește acest
document doar dacă aplici manual pe o copie mai veche din Overleaf.)

---

## 1. Mută subcapitolul de calibrare pe poziția a treia

**Taie** întregul bloc `\subsection{The Calibration Subsystem}\label{sec:calibration}`
din locul lui vechi (între *Anxiety Estimation and Alerting* și *Unattended Operation*)
și **inserează-l** imediat după subcapitolul *Communication with the Watch*, înainte de
*Signal Windows and Beat Detection*.

Ordinea finală a subcapitolelor:
structure → watch communication → **calibration** → windows/detection → artifacts →
weighting → estimation/alerting → unattended operation → persistence → verification.

## 2. În calibrare: prima frază + pragul de 0,02 g

**Înlocuiește** primul paragraf al subcapitolului de calibrare cu:

```latex
Calibration establishes the per-patient reference that everything in the
following subsections consumes (\reqFR{fr4}--\reqFR{fr6}). It reuses the
session's ordinary acquisition path: the phone commands the watch to start
streaming, collects 120 seconds of PPG and motion, commands it to stop, and
analyses the capture --- the watch has no calibration mode. The effective
sampling rate is derived from the capture's real time span, and the motion
samples yield the patient's mean still level and the 95th percentile of
motion, which replaces the default still-wrist floor of 0.02\,g with the
patient's own.
```

(Schimbările față de versiunea veche: „that every session judgement is made
against" → „that everything in the following subsections consumes"; finalul
frazei a doua definește explicit floor-ul implicit de 0,02 g.)

## 3. În calibrare: referință-înainte la ponderare

**Înlocuiește** finalul paragrafului cu medianele ferestruite:

```latex
Each candidate window must additionally pass the same quality
weighting a live window is subjected to
(Section~\ref{subsec:phone-weighting}), at a weight of at least 0.5 and with
at least twelve usable windows, so the median is taken over windows the
session itself would trust.
```

și, în paragraful de derivare a benzilor, **înlocuiește**
`the HRV ceiling left at the detector's measured limit.` cu:

```latex
the HRV ceiling left at the detector's measured limit
(Table~\ref{tab:staircase}).
```

## 4. În ponderare: dezambiguizarea raportului RMSSD/SDNN

**Înlocuiește** fraza care începe cu „Its second term ramps on the RMSSD/SDNN
ratio, the near-specific fingerprint..." cu:

```latex
Its second term ramps on the RMSSD/SDNN ratio --- the same statistic that
served in Section~\ref{subsec:phone-artifacts} as evidence, but for a
different failure: an isolated outlier pushes the ratio towards $\sqrt{2}$ and
is removed by the median rule, whereas \emph{sustained} alternation between
the systolic peak and the dicrotic notch drives it towards 2 and survives that
rule, since the alternating intervals agree with their neighbours. That
failure preserves the beat count and the mean interval, so consistency reads
1.00 while timing is destroyed, and it was observed on hardware producing
RMSSD of 300--550\,ms at a still wrist.
```

## 5. Tranziția la partea de relay

**Înlocuiește** începutul subcapitolului *Unattended Operation and Command
Handling*:

```latex
The remaining subsections leave the signal pipeline for the application's
other role: staying alive without supervision, obeying the console, and
persisting what the pipeline produces. The relay must survive backgrounding,
screen-off, process death, and reboot (\reqFR{fr8}, \reqFR{fr9}).
```

## 6. Reducerea figurilor la 2 + tabel

**Șterge** blocurile `\begin{figure}...\end{figure}` pentru:
- `confidence_weights.png` (din *Confidence Weighting*)
- `calibration_flow.png` (din calibrare)
- `command_roundtrip.png` (din *Unattended Operation*)
- `beat_detection_pipeline.png` (din finalul *Signal Windows and Beat Detection*)

**Păstrează** `phone_architecture.png` și tabelul staircase, și **înlocuiește**
figura de la finalul subcapitolului *Anxiety Estimation and Alerting* cu figura
fuzionată:

```latex
\begin{figure}[h]
\centering
\includegraphics[width=0.95\textwidth,keepaspectratio]{Figures/analysis_pipeline.png}
\caption{One analysis pass, executed once per second: the locked dual
snapshot, the beat-detection stages (filtering, adaptive peak picking,
sub-sample refinement), the artefact filters, cadence rejection on the
heart-rate path, confidence weighting, fused estimation, alert evaluation,
and the emission of the resulting sample to the interface, the record, and
the live channel.}
\label{fig:analysis-pipeline}
\end{figure}
```

## 7. În ponderare: floor vs. marginea de jos a benzii

**Înlocuiește**, în *Confidence Weighting*, trecerea de la fraza cu cele două
niveluri la fraza cu benzile implicite, inserând clauza de distincție:

```latex
The bands are distinct from the still-wrist floor
of Section~\ref{sec:calibration}: the floor (0.02\,g by default) decides
whether a single sample counts as moving at all --- it defines the active
fraction and gates the cadence search --- while a band's low edge is the level
at which trust begins to decay. With the default bands (HRV 0.03--0.12\,g, HR
0.08--0.35\,g), a still wrist measured at 0.006\,g leaves both weights at 1.00,
```

(Clauza se inserează imediat înainte de „With the default bands...", care rămâne
neschimbată în rest.)

## 8. În structura internă: rolul interfeței de pe telefon

**Adaugă**, în *Internal Structure*, imediat după fraza care descrie stratul de
prezentare ca observator opțional („...a session proceeds identically with the
screen off."):

```latex
The interface predates the console --- sessions were driven from
the phone before the desktop application existed --- and remains functional,
but in the deployed workflow it serves only setup and diagnosis: sign-in,
pairing checks, and on-device inspection. Every clinical action originates at
the console.
```

---

**Neschimbate intenționat:** secțiunea wear (referința `Section~\ref{sec:calibration}`
rezolvă acum la subcapitolul 3 al telefonului — convenție acceptată); numerotarea
etichetelor (`sec:calibration` rămâne pe subcapitol).
