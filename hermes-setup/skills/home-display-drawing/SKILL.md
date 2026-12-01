---
name: home-display-drawing
description: "Draw anything on a Hermes Home display with HTML, CSS and JavaScript."
version: 0.4.0
author: Elias Kanakidis
metadata:
  hermes:
    tags: [smart-home, display, html, chart, visualization]
    related_skills: [home-display-control, home-automation]
---

# Drawing on a home display

`home_device_call` with action `screen_draw` shows a page you write in a box above the dashboard. Use it whenever a picture says more than a sentence: several temperatures, a comparison, a course over time, a floor plan, a timetable, a recipe with steps, a countdown, a small animation. One value is spoken, not drawn.

## Steps

1. Get the real values first (Home Assistant tools, web, memory). Never draw invented numbers; leave out or mark what is missing.
2. Read the screen size: it is given with each message ("a full-size drawing has 371x605") and in `home_devices` (`screen.draw_width`, `screen.draw_height`).
3. Call `screen_draw`:
   - `html`: your page or just its body, with inline `<style>` and `<script>`
   - `title`: short, shown in the bar of the box
   - `width`, `height`: up to 100 = percent of the drawing area, above = pixels of your content. Default 100 x 70. Small things get a small box.
   - `seconds`: how long it stays after the conversation (default 45, up to 7200). Recipes and timers long, a quick look short.
4. Look at the answer: `box` is the real size, `errors` are script errors, `hint` says when the content does not fit. Correct it and draw again once; if in doubt check with `ui_screenshot`.
5. Say only the gist in one or two sentences.

`screen_run` with `js` changes the open drawing without redrawing (update a value, go to the next step) and returns the result of the script. `screen_clear` closes it. A new `screen_draw` without `width`/`height` keeps box and place. The user can move the box by its title, resize it at the corner and close it; so write fluid layouts.

## Rules of the box

- There is no network: no CDN, no web fonts, no remote pictures, no fetch. Draw with HTML/CSS, inline SVG or `<canvas>`; pictures only as `data:` URIs.
- The page cannot reach the app, files or storage. Buttons work inside the page only.
- At most 500 kB. `alert`, `prompt` and links do nothing.

## Look

- The box is dark glass: keep the body background transparent, text `#f5f5f7`, secondary `rgba(235,235,245,.7)`. Accents: blue `#5ac8fa`, green `#63e28b`, orange `#ffb547`, red `#ff6b5e`, violet `#af7bff`.
- It is read from across the room: text at least 16 px, key values 32 px and more, few elements, good contrast. Color never as the only sign.
- Use the full width: `display:grid` or `flex`, sizes in `%`, `vw`, `vh`, `clamp()`; `svg` with `viewBox` and `width:100%`.
- Text from third parties (names, messages, web pages) goes in with `textContent` or escaped, never as HTML.

## Example: temperatures

```html
<style>
  .g{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;padding:8px}
  .c{padding:14px 16px;border-radius:18px;background:rgba(255,255,255,.08)}
  .n{color:rgba(235,235,245,.7)} .t{font-size:38px;font-weight:600}
  .b{height:8px;border-radius:4px;background:rgba(255,255,255,.12);overflow:hidden} .b i{display:block;height:100%}
</style>
<div class="g" id="g"></div>
<script>
  const rooms=[["Wohnzimmer",21.4],["Schlafzimmer",18.2],["Bad",23.1]];
  for(const [n,t] of rooms){
    const c=document.createElement("div");c.className="c";
    c.innerHTML='<div class="n"></div><div class="t"></div><div class="b"><i></i></div>';
    c.children[0].textContent=n;c.children[1].textContent=t.toLocaleString("de")+" °C";
    const i=c.querySelector("i");i.style.width=Math.min(100,Math.max(0,(t-10)*5))+"%";
    i.style.background=t<19?"#5ac8fa":t<23?"#63e28b":"#ffb547";
    document.getElementById("g").append(c);
  }
</script>
```
