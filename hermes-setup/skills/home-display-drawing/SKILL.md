---
name: home-display-drawing
description: "Draw on a Hermes Home display: visuals, sliders, buttons, live values."
version: 0.5.0
author: Elias Kanakidis
metadata:
  hermes:
    tags: [smart-home, display, html, chart, controls, visualization]
    related_skills: [home-display-control, home-automation, home-display-delight]
---

# Drawing on a home display

`home_device_call` with action `screen_draw` shows a page you write in a box above the dashboard. Make it a habit: whenever a picture helps, the user gets one, and whenever something can be adjusted, the controls come with it. A look, controls and charts are built in, so ten lines are enough; short pages appear faster.

## Steps

1. Get the real values first (Home Assistant tools, web, memory). Never draw invented numbers; leave out or mark what is missing.
2. Screen size: given with each message ("a full-size drawing has 371x605") and in `home_devices` (`screen.draw_width`, `screen.draw_height`).
3. Call `screen_draw` with
   - `html`: the body, with inline `<style>` and `<script>` if needed
   - `title`: short, shown in the bar of the box
   - `width`, `height`: up to 100 = percent of the drawing area, above = pixels of your content. Default 100 x 70. Small things get a small box.
   - `seconds`: how long it stays after the conversation (default 45, up to 7200). Recipes and timers long, a quick look short.
   - `controls`, `watch`: see below
4. The answer tells the real size (`box`), script errors (`errors`) and whether it fits (`hint`). Correct and draw again once.
5. Say only the gist in one or two sentences.

`screen_run {js}` changes the open drawing and returns the result. `screen_clear` closes it. A new `screen_draw` without `width`/`height` keeps box and place. The user can move the box, resize it and close it: write fluid layouts.

## Built in

Layout: `.grid` (tiles side by side), `.col`, `.row`, `.grow`, `.center`, `.tile`. Text: `.big`, `.dim`, `.faint`, colors `.blue .green .orange .red .violet` (also `var(--blue)` …, `--accent`). Tiles fade in by themselves.

```html
<hh-ring value="21.4" min="10" max="30" unit="°C" label="Bad" color="var(--orange)"></hh-ring>
<hh-line points="18,19,21,20" labels="6,12,18" unit="°"></hh-line>
<hh-bars points="3,5,2" labels="Mo,Di,Mi" unit=" kWh"></hh-bars>
```

`input type=range`, `checkbox`, `number`, `text`, `time`, `color`, `select` and `button` are styled for fingers; `button.main` stands out, `.seg` puts buttons side by side.

## Controls

Declare what each control does; in the page the element only carries its name. No script needed.

```json
{"action": "screen_draw", "args": {
  "title": "Wohnzimmer", "height": 80, "seconds": 90,
  "html": "<div class=col><div class='tile row'><div class=grow><h3>Heizung</h3><div class=big data-value=temp data-unit='°C'></div><div class=dim>gerade <span data-value=now data-unit='°C'></span></div></div><hh-ring style='width:110px' data-value=now min=10 max=30 unit='°C'></hh-ring></div><div class=tile><input type=range data-set=temp min=16 max=26 step=.5></div><div class=tile><div class=row><span class=grow>Licht</span><input type=checkbox data-set=light></div><input type=range data-set=bright min=1 max=100></div><div class='tile seg'><button data-set=mode data-to=Abend>Abend</button><button data-set=mode data-to=Kino>Kino</button></div></div>",
  "controls": {
    "temp":   {"ha": "climate.set_temperature", "entity": "climate.wohnzimmer", "field": "temperature", "min": 16, "max": 26},
    "light":  {"ha": "light.toggle", "entity": "light.wohnzimmer"},
    "bright": {"ha": "light.turn_on", "entity": "light.wohnzimmer", "field": "brightness_pct", "min": 1, "max": 100},
    "mode":   {"ha": "select.select_option", "entity": "select.modus", "field": "option", "options": ["Abend", "Kino"]}},
  "watch": {"temp": "climate.wohnzimmer#temperature", "now": "climate.wohnzimmer#current_temperature", "light": "light.wohnzimmer", "mode": "select.modus"}}}
```

- `data-set=name`: the element is that control. Checkbox sends true/false (`toggle` becomes on/off), range and number a number, select and text their value, a button `data-to` (or just "pressed").
- `data-value=name`: shows a watched value or what a control is set to; `data-unit`, `data-digits`. Works on `hh-ring`, too.
- `watch`: `entity` for its state, `entity#attribute` for an attribute; refreshed every 3 seconds. A watch and a control with the same name belong together.
- A control is one of
  - `ha` + `entity` (+ `field`, `data`, `min`, `max`, `options`): lights, switches, climate, covers, fans, media players, scenes, numbers, selects, input helpers, humidifiers, vacuums, water heaters. Locks, alarm systems, garage doors, gates, scripts and automations are refused: those go through the conversation.
  - `device`: an action of the display itself (`volume_set` with `field: "percent"`, `brightness_set`, `media_play`, `media_pause`, `media_next`, `media_search`, `timer_set`, `timer_cancel`, `torch_set`, `home`, `app_open`)
  - `ask`: a question to you, e.g. `{"ask": "Zeig das Wetter für morgen"}`; `{value}` is replaced. Whoever touches is a guest.
- Always give `min`/`max` or `options`: they are enforced outside the page.
- In scripts: `hermes.set(name, value)` → `{ok}` or `{error}`, `hermes.on(values => …)`, `hermes.values`, `hermes.close()`. Only right after a touch.
- Not for guests. Home Assistant has to be in the `.env` of Hermes (`HASS_URL`, `HASS_TOKEN`).

## When to draw what

| Asked for | Draw |
|---|---|
| Temperatures, humidity, power, air | tiles with `hh-ring`, the course with `hh-line` |
| "Too cold", "darker", "what is the heating at" | do it, then the controls with the new state |
| Weather | icon (emoji or SVG), big temperature, `hh-line` of the day, rain |
| Music just started | title, artist, volume slider, pause/next buttons |
| Timer, recipe | big countdown or the current step with back/next buttons inside the page |
| Calendar, shopping, chores | list with check boxes (inside the page) |
| Comparison, plan, how something works | table, floor plan, small SVG animation |
| Scene or several switches done | one small tile that says what is on now |

One single plain value is spoken; add a small drawing only if it makes it nicer. Draw before your last sentence, and never let the user wait for decoration: if tools already took long, keep it to a tile or two.

## Rules of the box

- No network: no CDN, web fonts, remote pictures or fetch. Inline SVG, `<canvas>`, pictures as `data:` URIs.
- The page cannot reach the app, files or storage. At most 500 kB. `alert`, `prompt` and links do nothing.
- Transparent dark glass: no background on the body. Read from across the room: text at least 16 px, key values 32 px and more, good contrast, color never the only sign.
- Text from third parties (names, messages, web pages) goes in with `textContent` or escaped, never as HTML.
