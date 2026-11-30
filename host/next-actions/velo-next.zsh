# Source in an interactive Rex Zsh pane. All history access stays in its live line editor.
[[ -o interactive && -z ${_velo_next_listener-} ]] || return
zmodload zsh/net/socket && zmodload zsh/parameter && zmodload zsh/datetime || return 1
autoload -Uz add-zle-hook-widget add-zsh-hook
typeset -g _velo_next_helper=${${(%):-%x}:A:h}/pane.py
typeset -g _velo_next_path
_velo_next_path=$(command python3 "$_velo_next_helper" path) || return 1
# Only the owner can create entries in this directory. An existing pane provider owns its path.
[[ ! -e $_velo_next_path ]] || return 1
zsocket -l "$_velo_next_path" || return 1
typeset -gi _velo_next_listener=$REPLY
typeset -g _velo_next_token='' _velo_next_pending='' _velo_next_epoch=''
typeset -gi _velo_next_ack=-1
typeset -ga _velo_next_target
typeset -g _velo_next_instance="$EPOCHREALTIME-$RANDOM-$$"
typeset -gi _velo_next_line=0

_velo_next_begin() {
    (( ++_velo_next_line ))
    _velo_next_token="$_velo_next_instance-$_velo_next_line"
}
_velo_next_end() { _velo_next_token='' }
_velo_next_close() {
    [[ -n ${_velo_next_listener-} ]] || return
    zle -F $_velo_next_listener 2>/dev/null
    exec {_velo_next_listener}>&-
    command rm -f -- "$_velo_next_path"
}
_velo_next_socket() {
    emulate -L zsh
    local listener=$1 conn
    zsocket -a -t "$listener" || return
    conn=$REPLY
    _velo_next_request "$conn"
    if (( conn != _velo_next_ack )); then exec {conn}>&-; fi
}
_velo_next_request() {
    emulate -L zsh
    local conn=$1 req op session window block epoch cursor arg cmd
    local -a fields
    IFS= read -r -t 0.5 -u "$conn" req || return
    fields=( "${(@ps:\t:)req}" )
    op=$fields[1] session=$fields[2] window=$fields[3] block=$fields[4]
    epoch=$fields[5] cursor=$fields[6] arg=$fields[7]
    if [[ $block != $REX_BLOCK || $CONTEXT != start || -n $BUFFER || -n $PREBUFFER ||
          -z $_velo_next_token || $PENDING -gt 0 || $KEYS_QUEUED_COUNT -gt 0 ]]; then
        print -ru "$conn" -- CHANGED
        return
    fi
    case $op in
        OPEN) [[ ${#fields} == 4 ]] || return
              print -ru "$conn" -- "S"$'\t'"$_velo_next_token" ;;
        PAGE)
            [[ ${#fields} == 6 && $epoch == $_velo_next_token && $cursor == <-> ]] || return
            integer i=$cursor scanned=0 bytes=0
            (( i == 0 )) && i=$(( HISTCMD - 1 ))
            local -a rows
            while (( i > 0 && scanned < 32 )); do
                cmd=${history[$i]-}
                if [[ -n $cmd && $cmd != *[[:cntrl:]]* && $cmd != *$'\u2028'* && $cmd != *$'\u2029'* && ${#cmd} -le 16000 ]]; then
                    (( bytes += ${#cmd} ))
                    (( bytes > 48000 && scanned > 0 )) && break
                    rows+=( "$i"$'\t'"$cmd" )
                fi
                (( --i, ++scanned ))
            done
            print -ru "$conn" -- "P"$'\t'"$i"
            if (( ${#rows} )); then print -rlu "$conn" -- "${rows[@]}"; fi ;;
        SHELL)
            if [[ ${#fields} != 7 || $epoch != $_velo_next_token || $cursor != <-> || -z $arg ||
                  $arg == *[[:cntrl:]]* || ${history[$cursor]-} != "$arg" ]] ||
               ! command python3 "$_velo_next_helper" focus "$session" "$window" "$block"; then
                print -ru "$conn" -- CHANGED
                return
            fi
            # The callback and accept-line run on the editor's own event loop. Pending keys,
            # drafts, continuation prompts, and a different history entry cannot be submitted.
            if [[ $PENDING -gt 0 || $KEYS_QUEUED_COUNT -gt 0 || -n $BUFFER ]]; then
                print -ru "$conn" -- CHANGED
                return
            fi
            if (( _velo_next_ack >= 0 )); then print -ru "$conn" -- CHANGED; return; fi
            # ZLE waits for physical input after polling an fd. Wake a reserved widget and
            # retain the reply socket until the ordinary editor actually accepts the line.
            _velo_next_pending=$arg
            _velo_next_epoch=$epoch
            _velo_next_target=( "$session" "$window" "$block" )
            _velo_next_ack=$conn
            if ! command python3 "$_velo_next_helper" wake "$session" "$window" "$block"; then
                _velo_next_ack=-1
                _velo_next_pending=''
                print -ru "$conn" -- CHANGED
            fi ;;
        *) print -ru "$conn" -- CHANGED ;;
    esac
}
_velo_next_accept() {
    emulate -L zsh
    (( _velo_next_ack >= 0 )) || return
    local fd=$_velo_next_ack expected=$_velo_next_pending
    _velo_next_ack=-1
    _velo_next_pending=''
    if [[ $_velo_next_epoch != $_velo_next_token || -z $expected || $CONTEXT != start ||
          -n $BUFFER || -n $PREBUFFER || $PENDING -gt 0 || $KEYS_QUEUED_COUNT -gt 0 ]] ||
       ! command python3 "$_velo_next_helper" focus "${_velo_next_target[@]}"; then
        print -ru "$fd" -- CHANGED
    else
        _velo_next_token=''
        BUFFER=$expected
        CURSOR=${#BUFFER}
        zle .accept-line
        print -ru "$fd" -- SENT
    fi
    exec {fd}>&-
}
zle -N _velo_next_accept
bindkey -M emacs $'\e[7877~' _velo_next_accept
bindkey -M viins $'\e[7877~' _velo_next_accept
zle -N _velo_next_socket
zle -F -w $_velo_next_listener _velo_next_socket
add-zle-hook-widget line-init _velo_next_begin
add-zle-hook-widget line-finish _velo_next_end
add-zsh-hook zshexit _velo_next_close
