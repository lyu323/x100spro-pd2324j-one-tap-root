#!/system/bin/sh
# ksh.sh -- (re)install the arbitrary-read probe without touching anything else.
T=/sys/kernel/tracing
echo 0 > $T/tracing_on 2>/dev/null
[ -e $T/events/kprobes/rd/enable ] && echo 0 > $T/events/kprobes/rd/enable 2>/dev/null
[ -e $T/events/kprobes/rd/filter ] && echo 0 > $T/events/kprobes/rd/filter 2>/dev/null
# Remove ONLY our own probe. A bare "echo > kprobe_events" clears every kprobe
# on the system, including LSPosed's, which silently disables those tools until
# a reboot. ksh.sh registers "p:rd", so "-:rd" is the exact inverse.
echo -:rd > $T/kprobe_events 2>/dev/null
: > $T/trace
echo 'p:rd do_sys_openat2 p=$arg2 v=+0($arg2):x64' >> $T/kprobe_events || echo ADD_FAIL
echo 'comm == "rdtest" || comm == "modwalk"' > $T/events/kprobes/rd/filter
echo 1 > $T/events/kprobes/rd/enable
echo 1 > $T/tracing_on
echo "kprobe_events=$(wc -l < $T/kprobe_events)"
