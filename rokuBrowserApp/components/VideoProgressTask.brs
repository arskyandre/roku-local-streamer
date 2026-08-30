sub init()
    m.top.functionName = "saveProgress"
end sub

sub saveProgress()
    transfer = CreateObject("roUrlTransfer")
    port = CreateObject("roMessagePort")
    transfer.SetMessagePort(port)
    transfer.SetUrl(m.top.serverUrl + "/api/progress")
    transfer.AddHeader("Content-Type", "application/json")
    transfer.AddHeader("Accept", "application/json")

    payload = {
        device_id: m.top.deviceId
        media_id: m.top.mediaId
        position_seconds: m.top.positionSeconds
        duration_seconds: m.top.durationSeconds
        completed: m.top.completed
    }

    if not transfer.AsyncPostFromString(FormatJson(payload))
        finishWithError(0)
        return
    end if

    event = Wait(10000, port)
    if event = invalid
        transfer.AsyncCancel()
        finishWithError(0)
        return
    end if

    if Type(event) <> "roUrlEvent"
        transfer.AsyncCancel()
        finishWithError(0)
        return
    end if

    responseCode = event.GetResponseCode()
    m.top.responseCode = responseCode
    if responseCode >= 200 and responseCode < 300
        response = event.GetString()
        if response <> ""
            data = ParseJson(response)
            if data <> invalid
                m.top.result = data
                m.top.error = false
                m.top.finished = true
                return
            end if
        end if
    end if

    finishWithError(responseCode)
end sub

sub finishWithError(responseCode)
    m.top.responseCode = responseCode
    m.top.error = true
    m.top.finished = true
end sub
