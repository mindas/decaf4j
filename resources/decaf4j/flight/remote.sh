# decaf4j's part on a server whose JVMs are recorded. It is sent over ssh and read by sh from its input: nothing is
# installed, and what it writes lies in one folder in /tmp, which it removes. It needs Linux and, to speak to a JVM, one of
# perl, python and jcmd. The JVM records with its own Flight Recorder; no agent is loaded into it.
#
#   list                                  the JVMs that run, one a line
#   ask PID START COMMAND                 what a jcmd command answers in a JVM
#   start PID START ID SECONDS MEGABYTES  starts a recording, which ends by itself after SECONDS
#   fetch PID START ID                    writes what was recorded so far to the output
#   stop PID START ID                     ends the recording and removes its files
#
# START is when the process started, as /proc has it, so that a process that took its number later is left alone. A problem
# is told on the error output, on a line starting with "decaf4j: ", and by the exit code 3.

set -u
umask 077
LC_ALL=C
export LC_ALL

settings() {
    cat <<'SETTINGS'
@SETTINGS@
SETTINGS
}

fail() {
    echo "decaf4j: $1" >&2
    exit 3
}

field() {
    sed -n "s/^$2:[[:space:]]*//p" "/proc/$1/status" 2>/dev/null
}

last_word() {
    set -- $1
    [ $# -gt 0 ] && shift $(($# - 1))
    echo "${1:-}"
}

started() {
    sed 's/.*) //' "/proc/$1/stat" 2>/dev/null | cut -d ' ' -f 20
}

# A JVM is asked by a SIGQUIT, which would end one that doesn't catch it: one run with -Xrs, or only just starting.
catches_quit() {
    case "$(field "$1" SigCgt)" in
        *[4567cdefCDEF]) return 0 ;;
    esac
    return 1
}

list() {
    docker=
    for dir in /proc/[0-9]*; do
        pid="${dir#/proc/}"
        [ "$(cat "$dir/comm" 2>/dev/null)" = java ] || continue
        container="$(sed -n 's/.*[^0-9a-f]\([0-9a-f]\{64\}\).*/\1/p' "$dir/cgroup" 2>/dev/null | head -n 1)"
        uid="$(field "$pid" Uid | cut -f 2)"
        gid="$(field "$pid" Gid | cut -f 2)"
        inner="$(last_word "$(field "$pid" NSpid)")"
        # A process's files can be reached by its own user and by root. Those of a container also through docker.
        reach=no
        if ls "$dir/root/tmp/" >/dev/null 2>&1; then
            reach=direct
        elif [ -n "$container" ]; then
            if [ -z "$docker" ]; then
                docker=no
                docker version </dev/null >/dev/null 2>&1 && docker=yes
            fi
            [ "$docker" = yes ] && reach=docker
        fi
        name=
        if [ -n "$container" ] && docker inspect -f '{{.Name}}' "$container" </dev/null >/dev/null 2>&1; then
            name="$(docker inspect -f '{{.Name}}' "$container" </dev/null 2>/dev/null)"
        fi
        user="$(id -nu "$uid" 2>/dev/null)"
        printf 'jvm\t%s\t%s\t%s:%s\t%s\t%s\t%s\t%s\t%s\t' "$pid" "$(started "$pid")" "$uid" "$gid" "${user:-$uid}" "${inner:-$pid}" \
            "$container" "${name#/}" "$reach"
        tr '\000\t\n' '\037  ' < "$dir/cmdline" 2>/dev/null
        echo
    done
}

# Both do as jcmd does: make a file that tells the JVM to listen, wake it, and send the command through its socket in /tmp.
# They do it as the JVM's user, whose files it trusts, and see /tmp as the JVM does, which may be in a container.
PERL='
use strict; use IO::Socket::UNIX; use Socket;
my ($pid, $inner, $uid, $gid, $command) = @ARGV;
chdir("/proc/$pid/root/tmp") or die "decaf4j: the /tmp of process $pid cannot be reached: $!\n";
if ($> != $uid) { $) = "$gid $gid"; $> = $uid; }
$SIG{ALRM} = sub { die "decaf4j: the JVM does not answer\n"; };
alarm(60);
my $connect = sub { return IO::Socket::UNIX->new(Type => SOCK_STREAM, Peer => ".java_pid$inner"); };
my $s = $connect->();
if (!$s) {
    my $ask = ".attach_pid$inner";
    open(my $f, ">", $ask) or die "decaf4j: cannot write to /tmp: $!\n";
    close($f);
    kill("QUIT", $pid);
    for (my $i = 0; !$s && $i < 100; $i++) { select(undef, undef, undef, 0.1); $s = $connect->(); }
    unlink($ask);
}
$s or die "decaf4j: the JVM does not answer\n";
$| = 1;
syswrite($s, "1\0jcmd\0$command\0\0\0");
while (sysread($s, my $b, 65536)) { print $b; }
'

PYTHON='
import os, signal, socket, sys, time
pid, inner, uid, gid = int(sys.argv[1]), sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
def connect():
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.settimeout(60)
    try:
        s.connect(".java_pid" + inner)
        return s
    except (OSError, IOError):
        s.close()
        return None
try:
    os.chdir("/proc/%d/root/tmp" % pid)
    if os.geteuid() != uid:
        os.setegid(gid)
        os.seteuid(uid)
    s = connect()
    if s is None:
        ask = ".attach_pid" + inner
        os.close(os.open(ask, os.O_CREAT | os.O_WRONLY, 0o600))
        try:
            os.kill(pid, signal.SIGQUIT)
            end = time.time() + 10
            while s is None and time.time() < end:
                time.sleep(0.1)
                s = connect()
        finally:
            os.unlink(ask)
    if s is None:
        sys.exit("decaf4j: the JVM does not answer")
    s.sendall(b"1\0jcmd\0" + sys.argv[5].encode() + b"\0\0\0")
    out = getattr(sys.stdout, "buffer", sys.stdout)
    while True:
        b = s.recv(65536)
        if not b:
            break
        out.write(b)
except (OSError, IOError) as e:
    sys.exit("decaf4j: the JVM cannot be asked: %s" % e)
'

check() {
    pid="$1"
    [ "$(started "$pid")" = "$2" ] || fail "the program has ended"
    uid="$(field "$pid" Uid | cut -f 2)"
    gid="$(field "$pid" Gid | cut -f 2)"
    inner="$(last_word "$(field "$pid" NSpid)")"
    inner="${inner:-$pid}"
    tmp="/proc/$pid/root/tmp"
    catches_quit "$pid" || fail "this JVM cannot be asked: it runs with -Xrs, or is only just starting"
}

# Prints a JVM's answer to a jcmd command. The first line is a code, or the process's number from jcmd itself.
ask() {
    if perl -MIO::Socket::UNIX -e 1 </dev/null 2>/dev/null; then
        answer="$(perl -e "$PERL" "$pid" "$inner" "$uid" "$gid" "$1" </dev/null)" || exit 3
    elif command -v python3 >/dev/null 2>&1; then
        answer="$(python3 -c "$PYTHON" "$pid" "$inner" "$uid" "$gid" "$1" </dev/null)" || exit 3
    elif command -v python >/dev/null 2>&1; then
        answer="$(python -c "$PYTHON" "$pid" "$inner" "$uid" "$gid" "$1" </dev/null)" || exit 3
    else
        jcmd="$(command -v jcmd || true)"
        beside="$(dirname "$(readlink "/proc/$pid/exe" 2>/dev/null)" 2>/dev/null)/jcmd"
        [ -z "$jcmd" ] && [ -x "$beside" ] && jcmd="$beside"
        [ -n "$jcmd" ] || fail "there is no perl, python or jcmd here to ask the JVM with"
        answer="$("$jcmd" "$pid" "$1" </dev/null 2>&1)" || fail "$(echo "$answer" | tail -n 1)"
    fi
    echo "$answer" | sed 1d
}

free_megabytes() {
    df -Pk "$tmp" 2>/dev/null | awk 'NR == 2 { print int($4 / 1024) }'
}

start() {
    id="$1"
    folder="$tmp/decaf4j-$id"
    free="$(free_megabytes)"
    # The JVM writes its recording there, and a copy of it for each fetch.
    if [ -n "$free" ] && [ "$free" -lt $(($3 * 2 + 200)) ]; then
        fail "only $free MB are free in the program's /tmp"
    fi
    # What was left when a connection broke off. No recording runs for as long as a day.
    find "$tmp" -maxdepth 1 -type d -name 'decaf4j-????????????' -user "$uid" -mtime +0 -exec rm -rf {} + 2>/dev/null
    others="$(ask JFR.check)" || exit 3
    case "$others" in
        *name=*) echo others ;;
    esac
    mkdir "$folder" || fail "cannot write to the program's /tmp"
    settings > "$folder/settings.jfc"
    if [ "$(id -u)" != "$uid" ]; then
        chown -R "$uid:$gid" "$folder" || fail "cannot give the recording's folder to the program's user"
    fi
    inside="/tmp/decaf4j-$id"
    limits="duration=$2s maxsize=$3m"
    answer="$(ask "JFR.start name=decaf4j-$id settings=$inside/settings.jfc disk=true $limits filename=$inside/end.jfr")"
    case "$answer" in
        *"Started recording"*) echo started ;;
        *)
            rm -rf "$folder"
            fail "the JVM did not start recording: $(echo "${answer:-no answer}" | tr '\n' ' ')"
            ;;
    esac
}

fetch() {
    folder="$tmp/decaf4j-$1"
    [ -d "$folder" ] || fail "the recording is gone"
    answer="$(ask "JFR.dump name=decaf4j-$1 filename=/tmp/decaf4j-$1/part.jfr")"
    if [ -s "$folder/part.jfr" ]; then
        cat "$folder/part.jfr"
        rm -f "$folder/part.jfr"
    elif [ -s "$folder/end.jfr" ]; then
        # Its time was over, and the JVM wrote it all.
        echo "decaf4j-ended" >&2
        cat "$folder/end.jfr"
    else
        fail "the JVM gave no recording: $(echo "$answer" | tr '\n' ' ')"
    fi
}

stop() {
    ask "JFR.stop name=decaf4j-$1" >/dev/null
    rm -rf "$tmp/decaf4j-$1"
    echo stopped
}

main() {
    [ -r /proc/self/status ] || fail "this is not a Linux server"
    command="${1:-}"
    [ $# -gt 0 ] && shift
    if [ "$command" = list ]; then
        list
        return
    fi
    check "$1" "$2"
    shift 2
    case "$command" in
        ask) ask "$1" ;;
        start) start "$1" "$2" "$3" ;;
        fetch) fetch "$1" ;;
        stop) stop "$1" ;;
        *) fail "unknown command $command" ;;
    esac
}

# All of the script is read before anything runs, so that no command it starts takes the rest as its input.
main "$@"
