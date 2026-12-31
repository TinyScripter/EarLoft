# Holiday logos

`generate.py` builds the holiday variants of the wide logo (`logo_wide_<holiday>.xml`, `logo_wide_<holiday>_light.xml`)
and the particles that rise from the chimney when the logo is tapped (`ic_logo_snowflake`, `ic_logo_egg`, `ic_logo_bat`,
`ic_logo_star`, `ic_logo_heart`, `ic_logo_confetti`, `ic_logo_balloon`). The base artwork is read from `logo_wide.xml` and
`logo_wide_light.xml`; the "o" of "Loft" is dropped from the wordmark and replaced by the holiday object (bauble, painted
egg, jack-o'-lantern, clock, ringed planet, record, heart, clown's nose, balloon). The list of variants is at the top of
`generate.py`; fireworks and the warp effect are drawn in code (`PlayfulAppLogo.kt`).

```sh
python3 tools/holiday-logos/generate.py                          # writes into app/src/main/res/drawable
python3 tools/holiday-logos/generate.py --svg build/holiday-logos  # plus SVG copies to look at
```

Only the Python standard library is needed. To look at the SVG copies as PNGs, for example:
`uvx --with cairosvg python -c "import cairosvg; cairosvg.svg2png(url='build/holiday-logos/logo_wide_easter.svg', write_to='/tmp/easter.png')"`.

Edit the decorations in `generate.py` and run it again; never edit the generated drawables by hand. If the base logo
changes, check the constants for the "o" (`O_BOX`), the emblem and the roof, which are measured from the artwork.

Which variant is shown when: `HolidayLogo.kt` (`holidayOn`), switchable under Settings → Appearance and sections.
