# VHS tape for the `validate` command demo GIF.
# Render it with `./mill website.screenshots`, which builds the native `ohi`, puts it on the PATH
# and runs vhs in website/.

Output src/assets/validate.gif

Require ohi

Set Shell bash
Set FontFamily "JetBrains Mono"
Set FontSize 16
Set Width 1580
Set Height 350
Set Padding 24
Set Margin 0
Set BorderRadius 0
Set Theme "Catppuccin Mocha"
Set TypingSpeed 55ms
Set PlaybackSpeed 1.0

# Use a clean prompt and run from the example folder so the typed path stays short.
Hide
Type "export PS1='$ '" Enter
Type "cd examples" Enter
Type "clear" Enter
Show

Sleep 600ms
Type "ohi linkml validate with_errors.yaml"
Sleep 700ms
Enter

Sleep 5.5s
