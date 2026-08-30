sub init()
    m.currentPath = ""
    m.pathHistory = []
    m.deviceId = getStableDeviceId()
    m.serverUrl = ""

    m.currentVideoItem = invalid
    m.currentMediaId = ""
    m.lastKnownPosition = 0.0
    m.lastKnownDuration = 0.0
    m.lastQueuedPosition = 0.0
    m.resumeTarget = 0.0
    m.resumeApplied = false
    m.applyingResume = false
    m.closingVideo = false
    m.playbackFinished = false
    m.pendingProgressSaves = []
    m.progressTask = invalid
    m.folderToggleTask = invalid
    m.saveClock = CreateObject("roTimespan")

    m.titleLabel = m.top.FindNode("titleLabel")
    m.statusLabel = m.top.FindNode("statusLabel")
    m.serverIndicator = m.top.FindNode("serverIndicator")
    m.videoGrid = m.top.FindNode("videoGrid")
    m.refreshButton = m.top.FindNode("refreshButton")
    m.libraryMessage = m.top.FindNode("libraryMessage")
    m.libraryState = m.top.FindNode("libraryState")
    m.libraryStateAccent = m.top.FindNode("libraryStateAccent")
    m.videoPlayer = m.top.FindNode("videoPlayer")

    m.serverDiscoveryTask = CreateObject("roSGNode", "ServerDiscoveryTask")
    m.serverDiscoveryTask.ObserveField("message", "onServerMessage")
    m.serverDiscoveryTask.ObserveField("serverUrl", "onServerDiscovered")
    m.serverDiscoveryTask.control = "RUN"

    m.refreshButton.ObserveField("buttonSelected", "onRefreshSelected")
    m.videoGrid.ObserveField("itemSelected", "onItemSelected")
    m.videoPlayer.ObserveField("position", "onVideoPositionChanged")
    m.videoPlayer.ObserveField("duration", "onVideoDurationChanged")
    m.videoPlayer.ObserveField("state", "onVideoStateChanged")

    m.videoGrid.SetFocus(true)
end sub

function getStableDeviceId() as string
    deviceInfo = CreateObject("roDeviceInfo")
    channelClientId = deviceInfo.GetChannelClientId()
    if channelClientId <> invalid and channelClientId <> ""
        return channelClientId
    end if

    registry = CreateObject("roRegistrySection", "rokuAnimeProgress")
    fallbackId = registry.Read("deviceId")
    if fallbackId <> invalid and fallbackId <> ""
        return fallbackId
    end if

    now = CreateObject("roDateTime")
    fallbackId = "fallback-" + now.AsSeconds().ToStr() + "-" + Rnd(2147483646).ToStr()
    registry.Write("deviceId", fallbackId)
    registry.Flush()
    return fallbackId
end function

sub openFolder(path as string)
    m.pathHistory.Push(m.currentPath)
    m.currentPath = path
    loadVideoList()
end sub

sub playVideo(video)
    m.currentVideoItem = video
    m.currentMediaId = video.mediaId
    m.lastKnownPosition = 0.0
    m.lastKnownDuration = video.progressDuration
    m.lastQueuedPosition = 0.0
    m.resumeTarget = getResumePosition(video)
    m.resumeApplied = false
    m.applyingResume = false
    m.closingVideo = false
    m.playbackFinished = false
    m.saveClock.Mark()

    videoContent = CreateObject("roSGNode", "ContentNode")
    videoContent.url = m.serverUrl + video.videoPath
    videoContent.streamFormat = "mp4"
    videoContent.title = video.title

    m.videoPlayer.content = videoContent
    m.videoPlayer.visible = true
    m.videoPlayer.SetFocus(true)
    m.videoPlayer.control = "play"
end sub

function getResumePosition(video)
    if video.progressCompleted
        return 0.0
    end if

    position = video.progressPosition
    duration = video.progressDuration
    if position < 10
        return 0.0
    end if

    if duration > 0
        if position >= duration * 0.95
            return 0.0
        end if
        if duration >= 60 and position >= duration - 30
            return 0.0
        end if
    end if
    return position
end function

sub onItemSelected()
    selectedIndex = m.videoGrid.itemSelected
    if selectedIndex < 0
        return
    end if
    selectedItem = m.videoGrid.content.GetChild(selectedIndex)
    if selectedItem = invalid
        return
    end if
    if selectedItem.itemType = "folder"
        openFolder(selectedItem.itemPath)
    else if selectedItem.itemType = "video"
        playVideo(selectedItem)
    end if
end sub

sub updateBreadcrumb()
    if m.currentPath = ""
        m.titleLabel.text = "Biblioteca"
        return
    end if
    breadcrumb = "Biblioteca > " + m.currentPath.Replace("/", " > ")
    maxLength = 65
    if breadcrumb.Len() > maxLength
        breadcrumb = "..." + Right(breadcrumb, maxLength - 3)
    end if
    m.titleLabel.text = breadcrumb
end sub

sub loadVideoList()
    m.videoGrid.content = invalid
    m.libraryMessage.text = "Atualizando..."
    m.libraryMessage.visible = true
    m.libraryMessage.color = "0xE9ECF4FF"
    m.libraryStateAccent.color = "0xFF4F8BFF"
    m.libraryState.visible = true

    m.videoListTask = CreateObject("roSGNode", "VideoListTask")
    m.videoListTask.path = m.currentPath
    m.videoListTask.deviceId = m.deviceId
    m.videoListTask.serverUrl = m.serverUrl
    m.videoListTask.ObserveField("items", "onLibraryLoaded")
    m.videoListTask.ObserveField("error", "onVideoListError")
    m.videoListTask.control = "RUN"
    updateBreadcrumb()
end sub

sub onLibraryLoaded()
    items = m.videoListTask.items
    if items = invalid or items.Count() = 0
        m.videoGrid.content = invalid
        m.libraryMessage.text = "Nenhum item encontrado"
        m.libraryMessage.visible = true
        m.libraryStateAccent.color = "0x7886A5FF"
        m.libraryState.visible = true
        m.refreshButton.SetFocus(true)
        return
    end if

    content = CreateObject("roSGNode", "ContentNode")
    for each libraryItem in items
        item = content.CreateChild("ContentNode")
        addLibraryItemFields(item)

        item.itemType = libraryItem.type
        item.thumbnailUrl = libraryItem.thumbnail

        if libraryItem.type = "folder"
            item.title = libraryItem.name
            item.itemPath = libraryItem.path
            progress = libraryItem.progress
            if progress <> invalid
                item.progressPercent = clampPercent(progress.percent)
                item.progressCompleted = progress.completed
            end if
        else if libraryItem.type = "video"
            item.title = libraryItem.title
            item.videoPath = libraryItem.path
            item.mediaId = libraryItem.media_id

            progress = libraryItem.progress
            if progress <> invalid
                item.progressPosition = progress.position_seconds
                item.progressDuration = progress.duration_seconds
                item.progressPercent = clampPercent(progress.percent)
                item.progressCompleted = progress.completed
            end if
        end if

        if libraryItem.thumbnail <> ""
            item.thumbnailUrl = m.serverUrl + libraryItem.thumbnail
        else
            item.thumbnailUrl = ""
        end if
    end for

    m.videoGrid.content = content
    m.libraryMessage.visible = false
    m.libraryState.visible = false
    m.videoGrid.SetFocus(true)
end sub

sub addLibraryItemFields(item)
    item.AddField("itemType", "string", false)
    item.AddField("itemPath", "string", false)
    item.AddField("videoPath", "string", false)
    item.AddField("thumbnailUrl", "string", false)
    item.AddField("mediaId", "string", false)
    item.AddField("progressPosition", "float", false)
    item.AddField("progressDuration", "float", false)
    item.AddField("progressPercent", "integer", false)
    item.AddField("progressCompleted", "boolean", false)
end sub

function clampPercent(value) as integer
    if value = invalid
        return 0
    end if
    if value < 0
        return 0
    end if
    if value > 100
        return 100
    end if
    return Int(value)
end function

sub onVideoListError()
    if m.videoListTask.error
        m.videoGrid.content = invalid
        m.libraryMessage.text = "Não foi possível carregar a biblioteca"
        m.libraryMessage.visible = true
        m.libraryMessage.color = "0xFFD8DFFF"
        m.libraryStateAccent.color = "0xFF667AFF"
        m.libraryState.visible = true
    end if
end sub

sub onRefreshSelected()
    loadVideoList()
end sub

sub onVideoDurationChanged()
    duration = m.videoPlayer.duration
    if duration > 0
        m.lastKnownDuration = duration
    end if
end sub

sub onVideoPositionChanged()
    if m.currentMediaId = "" or m.closingVideo
        return
    end if

    position = m.videoPlayer.position
    if position < 0
        return
    end if

    if m.applyingResume
        if position >= m.resumeTarget - 3
            m.applyingResume = false
            m.lastKnownPosition = position
            m.lastQueuedPosition = position
            m.saveClock.Mark()
        end if
        return
    end if

    if position > 0
        m.lastKnownPosition = position
    end if

    if m.videoPlayer.state = "playing" and position > 0
        if m.saveClock.TotalSeconds() >= 10 and Abs(position - m.lastQueuedPosition) >= 1
            queueProgressSave(position, m.lastKnownDuration, false)
        end if
    end if
end sub

sub onVideoStateChanged()
    if m.currentMediaId = "" or m.closingVideo
        return
    end if

    state = m.videoPlayer.state
    if state = "playing"
        applyResumeIfNeeded()
    else if state = "paused"
        queueUsefulProgress(false)
    else if state = "finished"
        m.playbackFinished = true
        position = m.lastKnownPosition
        if m.lastKnownDuration > 0
            position = m.lastKnownDuration
        end if
        queueProgressSave(position, m.lastKnownDuration, true)
    else if state = "error"
        queueUsefulProgress(false)
    end if
end sub

sub applyResumeIfNeeded()
    if m.resumeApplied
        return
    end if
    m.resumeApplied = true
    if m.resumeTarget < 10
        return
    end if

    m.applyingResume = true
    m.videoPlayer.seek = m.resumeTarget
end sub

sub queueUsefulProgress(completed as boolean)
    position = m.lastKnownPosition
    if position <= 0 and not completed
        return
    end if
    queueProgressSave(position, m.lastKnownDuration, completed)
end sub

sub queueProgressSave(position, duration, completed as boolean)
    if m.currentMediaId = ""
        return
    end if
    if position < 0 or duration < 0
        return
    end if
    if position <= 0 and not completed
        return
    end if
    if duration > 0 and position > duration
        position = duration
    end if

    m.lastQueuedPosition = position
    m.saveClock.Mark()
    enqueueProgressSave(m.currentMediaId, position, duration, completed)
end sub

sub enqueueProgressSave(mediaId as string, position, duration, completed as boolean)
    if mediaId = "" or position < 0 or duration < 0
        return
    end if
    if duration > 0 and position > duration
        position = duration
    end if

    save = {
        deviceId: m.deviceId
        mediaId: mediaId
        position: position
        duration: duration
        completed: completed
    }

    replaced = false
    for index = 0 to m.pendingProgressSaves.Count() - 1
        if m.pendingProgressSaves[index].mediaId = mediaId
            m.pendingProgressSaves[index] = save
            replaced = true
            exit for
        end if
    end for
    if not replaced
        m.pendingProgressSaves.Push(save)
    end if

    updateLibraryItemProgress(mediaId, position, duration, invalid, completed)
    startNextProgressSave()
end sub

sub startNextProgressSave()
    if m.progressTask <> invalid or m.pendingProgressSaves.Count() = 0
        return
    end if

    save = m.pendingProgressSaves[0]
    m.pendingProgressSaves.Delete(0)
    task = CreateObject("roSGNode", "VideoProgressTask")
    task.serverUrl = m.serverUrl
    task.deviceId = save.deviceId
    task.mediaId = save.mediaId
    task.positionSeconds = save.position
    task.durationSeconds = save.duration
    task.completed = save.completed
    task.ObserveField("finished", "onProgressSaveFinished")
    m.progressTask = task
    task.control = "RUN"
end sub

sub onProgressSaveFinished()
    task = m.progressTask
    if task = invalid
        return
    end if

    if not task.error and task.result <> invalid
        result = task.result
        if not hasPendingProgressForMedia(result.media_id)
            updateLibraryItemProgress(result.media_id, result.position_seconds, result.duration_seconds, result.percent, result.completed)
        end if
    end if

    m.progressTask = invalid
    startNextProgressSave()
end sub

function hasPendingProgressForMedia(mediaId as string) as boolean
    for each save in m.pendingProgressSaves
        if save.mediaId = mediaId
            return true
        end if
    end for
    return false
end function

sub toggleFocusedProgress()
    content = m.videoGrid.content
    focusedIndex = m.videoGrid.itemFocused
    if content = invalid or focusedIndex < 0
        return
    end if

    item = content.GetChild(focusedIndex)
    if item = invalid
        return
    end if

    if item.itemType = "folder"
        toggleFolderProgress(item.itemPath)
        return
    else if item.itemType <> "video"
        return
    end if

    percent = clampPercent(item.progressPercent)
    if item.progressCompleted or percent > 85
        enqueueProgressSave(item.mediaId, 0, item.progressDuration, false)
    else
        position = 0
        if item.progressDuration > 0
            position = item.progressDuration
        end if
        enqueueProgressSave(item.mediaId, position, item.progressDuration, true)
    end if
end sub

sub toggleFolderProgress(path as string)
    if path = "" or m.folderToggleTask <> invalid
        return
    end if

    task = CreateObject("roSGNode", "FolderProgressTask")
    task.serverUrl = m.serverUrl
    task.path = path
    task.deviceId = m.deviceId
    task.ObserveField("finished", "onFolderToggleFinished")
    m.folderToggleTask = task
    task.control = "RUN"
end sub

sub onFolderToggleFinished()
    task = m.folderToggleTask
    if task = invalid
        return
    end if

    if not task.error and task.result <> invalid
        updateFolderProgress(task.result.path, task.result.completed)
    end if

    m.folderToggleTask = invalid
end sub

sub updateFolderProgress(path as string, completed as boolean)
    content = m.videoGrid.content
    if content = invalid
        return
    end if

    for index = 0 to content.GetChildCount() - 1
        item = content.GetChild(index)
        if item <> invalid and item.itemType = "folder" and item.itemPath = path
            item.progressCompleted = completed
            item.progressPercent = 0
            if completed
                item.progressPercent = 100
            end if
            return
        end if
    end for
end sub

sub updateLibraryItemProgress(mediaId as string, position, duration, percentValue, completed as boolean)
    content = m.videoGrid.content
    if content = invalid
        return
    end if

    percent = 0
    if percentValue <> invalid
        percent = clampPercent(percentValue)
    else if completed
        percent = 100
    else if duration > 0
        percent = clampPercent(position * 100 / duration)
    end if

    for index = 0 to content.GetChildCount() - 1
        item = content.GetChild(index)
        if item <> invalid and item.itemType = "video" and item.mediaId = mediaId
            item.progressPosition = position
            item.progressDuration = duration
            item.progressPercent = percent
            item.progressCompleted = completed
            return
        end if
    end for
end sub

sub closeVideo()
    if m.currentMediaId <> ""
        queueUsefulProgress(m.playbackFinished)
    end if

    m.closingVideo = true
    m.videoPlayer.control = "stop"
    m.videoPlayer.visible = false
    m.videoPlayer.content = invalid
    m.currentMediaId = ""
    m.currentVideoItem = invalid
    m.applyingResume = false
    m.videoGrid.SetFocus(true)
end sub

sub goToParentFolder()
    if m.pathHistory.Count() = 0
        return
    end if
    lastIndex = m.pathHistory.Count() - 1
    m.currentPath = m.pathHistory[lastIndex]
    m.pathHistory.Delete(lastIndex)
    loadVideoList()
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press
        return false
    end if
    if key = "back" and m.videoPlayer.visible
        closeVideo()
        return true
    end if
    if key = "play" and m.videoGrid.HasFocus()
        toggleFocusedProgress()
        return true
    end if
    if key = "back" and m.currentPath <> ""
        goToParentFolder()
        return true
    end if
    if key = "replay" and m.videoGrid.HasFocus()
        loadVideoList()
        return true
    end if
    if key = "up" and m.videoGrid.HasFocus()
        if m.videoGrid.itemFocused < m.videoGrid.numColumns
            m.refreshButton.SetFocus(true)
            return true
        end if
        return false
    end if
    if key = "down" and m.refreshButton.HasFocus()
        m.videoGrid.SetFocus(true)
        return true
    end if
    return false
end function

sub onServerMessage()
    m.statusLabel.text = m.serverDiscoveryTask.message
    if Left(m.serverDiscoveryTask.message, 9) = "Conectado"
        m.serverIndicator.color = "0x56D6A7FF"
    else
        m.serverIndicator.color = "0xFF667AFF"
    end if
end sub

sub onServerDiscovered()
    if m.serverDiscoveryTask.serverUrl = invalid or m.serverDiscoveryTask.serverUrl = ""
        return
    end if
    m.serverUrl = m.serverDiscoveryTask.serverUrl
    loadVideoList()
end sub
