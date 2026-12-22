#!/system/bin/sh
D="$1"
mkdir -p "$D" || exit 1
[ -p "$D/cmd" ] || mkfifo "$D/cmd" || exit 1
: > "$D/out"
chmod 666 "$D/cmd" "$D/out"

while true; do
    if IFS= read -r CMD < "$D/cmd"; then
        : > "$D/out"
        if [ -n "$CMD" ]; then
            /system/bin/sh -c "$CMD" >> "$D/out" 2>&1
            RC=$?
        else
            RC=0
        fi
        printf '%s\n' "--- rc=$RC ---" >> "$D/out"
    fi
done
