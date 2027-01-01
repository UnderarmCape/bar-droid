-- BAR Droid input mode: with a mouse and keyboard the game is BAR as on a PC (Kailil, 2027-01-01: "when in mouse and key
-- mode, no vanilla UI elemtns should be hidden. the game should look 100percent ui and play 100percent vanilla with no
-- mobile specific logic or commands or anything"). The app (InputMode.java) decides which controls have the game and says
-- so in the touch log ("src touch|pad|mouse", bardroid_touch.lua keeps it in WG.BarDroidInput) and, for a game that
-- starts, in LuaUI/Config/bardroid_input.txt ("mouse only"). When the mouse takes over, every one of the app's widgets
-- below is taken out and BAR's own are put in, the interface scale, edge scrolling and the camera's lock BAR's; when
-- fingers or the gamepad take over, the other way. What stays in: this widget, the touch camera (bardroid_touch.lua: it
-- reads the app's log and answers it; no fingers, no camera moves), the benchmark's and the cap on nano spray, a
-- graphics setting.
--
-- Each side remembers its own widgets and settings: Grid menu or Build menu, a panel switched off in BAR's widget list,
-- the interface's scale. bardroid_widgets_touch.txt and bardroid_widgets_mouse.txt: "<order> <name>" a line, 0 off;
-- Spring settings BarDroidPhone<key> and BarDroidPc<key>; BarDroidUiMode says which side BYAR.lua holds now.
-- launch-bar.sh does the same before the engine starts (mode_before, mode_after), so a game begins with the right side.
-- Switching in a game needs BAR's widget handler, which only the game's own widgets get (the phone engine). With BAR's
-- official engine the side a game started with stays, and the app's panels step aside for the mouse as before.
--
-- It also has the switch "Mouse and keyboard only" in BAR's settings (Kailil, 2027-01-01: "add a HARD toggle in the
-- controls section in game and in the launcher"): bardroid_controls.txt, "only 1" or "only 0", for the app.

function widget:GetInfo()
	return {
		name = "BAR Droid input mode",
		desc = "BAR's own interface with a mouse and keyboard, the app's with touch or a gamepad",
		author = "BAR Droid",
		license = "GPL-3.0-or-later",
		layer = -3000000, -- (first of all: BAR's panels ask WG.BarDroidVanilla as they start, in their phone versions)
		enabled = true,
		handler = true,
	}
end

-- launch-bar.sh reads these two lists out of this file (mode_names): one name a line, the marks as they are.
local APPS = { -- bardroid-mode app
	"BAR Droid builder queue",
	"BAR Droid chat",
	"BAR Droid info",
	"BAR Droid player list",
	"BAR Droid spectate",
	"BAR Droid minimap",
	"BAR Droid layout",
	"BAR Droid build menu",
	"BAR Droid order menu",
	"BAR Droid gamepad",
	"BAR Droid path speed",
	"BAR Droid pad first person",
	"BAR Droid build ranges",
	"BAR Droid sensor ranges",
	"BAR Droid portrait",
	"BAR Droid mission info",
	"BAR Droid retreat",
	"BAR Droid presets",
	"BAR Droid auto mex",
	"BAR Droid team stats",
	"BAR Droid top bar",
	"BAR Droid settings",
	"BAR Droid camera controls",
	"BAR Droid walls",
} -- bardroid-mode end
local BARS = { -- bardroid-mode bars
	"Grid menu",
	"Build menu",
	"Order menu",
	"Options",
	"TeamStats",
	"Mission Info",
	"Info",
	"Minimap",
	"Picture-in-Picture Minimap",
	"Ecostats",
	"Keybind/Mouse Info",
	"Changelog Info",
	"Screen Mode Info",
	"Show Builder Queue",
	"Commands FX",
	"Reclaim Field Highlight",
	"Jammed Units Highlight",
	"Sensor Ranges Sonar",
	"Sensor Ranges Radar",
	"Sensor Ranges LOS",
} -- bardroid-mode end

-- BAR's widget and the app's copy that stands in its place on the touch side
local COPIES = {
	["Build menu"] = "BAR Droid build menu",
	["Order menu"] = "BAR Droid order menu",
	["Mission Info"] = "BAR Droid mission info",
	TeamStats = "BAR Droid team stats",
	Options = "BAR Droid settings",
}

-- The settings each side has its own value of: BAR's and the engine's defaults for the mouse, the phone's for the rest
-- (launch-bar.sh MODE_KEYS has the same). ui_scale on the phone's side goes by the screen (WG.BarDroidPhoneScale).
local SETTINGS = {
	{ key = "ui_scale", float = true, mouse = 1, touch = 1 },
	{ key = "WindowedEdgeMove", mouse = 1, touch = 0 },
	{ key = "FullscreenEdgeMove", mouse = 1, touch = 0 },
	{ key = "DoubleClickTime", mouse = 200, touch = 350 },
	{ key = "CamSpringLockCardinalDirections", mouse = 1, touch = 0 },
}

local INPUT = "LuaUI/Config/bardroid_input.txt"
local CONTROLS = "LuaUI/Config/bardroid_controls.txt"
local STATES = { touch = "LuaUI/Config/bardroid_widgets_touch.txt", mouse = "LuaUI/Config/bardroid_widgets_mouse.txt" }

local side = "touch" -- whose interface is up: "touch" (the gamepad's too) or "mouse"
local only = false
local pending = nil -- a change under way: what finish() still has to do
local failed = false -- (an error in a change: left as it is, not tried again every frame)
local optionsFor = nil

local function readLine(path)
	local f = io.open(path, "r")
	if not f then
		return nil
	end
	local s = f:read("*l")
	f:close()
	return s
end

local function writeWhole(path, text)
	local f = io.open(path .. ".tmp", "w")
	if not f then
		return
	end
	f:write(text)
	f:close()
	local ok, renamed = pcall(os.rename, path .. ".tmp", path)
	if not (ok and renamed) then -- (Windows: rename does not replace a file)
		pcall(os.remove, path)
		pcall(os.rename, path .. ".tmp", path)
	end
end

-- BAR's own widget handler, or nil (a user widget gets a stand-in whose every member answers: bardroid_touch.lua's
-- uiRescale.handler says why it is read past its metatable)
local function handler()
	local wh, get = widgetHandler, rawget
	if wh and get and type(get(wh, "widgets")) == "table" and type(get(wh, "knownWidgets")) == "table"
		and type(get(wh, "orderList")) == "table" and type(get(wh, "DisableWidget")) == "function"
		and type(get(wh, "EnableWidget")) == "function" and type(get(wh, "SaveConfigData")) == "function"
		and type(get(wh, "ViewResize")) == "function" then
		return wh
	end
end

-- a side's widgets as they are now, and as its file has them
local function remember(wh, which)
	local lines = {}
	for _, list in ipairs({ APPS, BARS }) do
		for _, name in ipairs(list) do
			local ki = wh.knownWidgets[name]
			if ki then
				lines[#lines + 1] = (ki.active and math.max(1, wh.orderList[name] or 1) or 0) .. " " .. name
			end
		end
	end
	writeWhole(STATES[which], table.concat(lines, "\n") .. "\n")
end
local function remembered(which)
	local orders = {}
	local f = io.open(STATES[which], "r")
	if f then
		for line in f:lines() do
			local order, name = line:match("^(%-?%d+) (.-)%s*$")
			if order then
				orders[name] = tonumber(order)
			end
		end
		f:close()
	end
	return orders
end

local function getSetting(s)
	if s.float then
		return Spring.GetConfigFloat(s.key, s.mouse) or s.mouse
	end
	return Spring.GetConfigInt(s.key, s.mouse) or s.mouse
end

-- The settings of the side that goes kept, those of the side that comes set. True when the interface's scale changed.
local function swapSettings(to)
	local rescaled = false
	for _, s in ipairs(SETTINGS) do
		local now = getSetting(s)
		local kept, comes = "BarDroidPhone" .. s.key, "BarDroidPc" .. s.key
		if to == "touch" then
			kept, comes = comes, kept
		end
		Spring.SetConfigString(kept, tostring(now))
		local want = tonumber(Spring.GetConfigString(comes, "") or "") or s[to]
		if to == "touch" and s.key == "ui_scale" and WG.BarDroidPhoneScale then
			want = WG.BarDroidPhoneScale() or want -- (folded or unfolded since)
		end
		if math.abs(now - want) > 0.001 then
			if s.float then
				Spring.SetConfigFloat(s.key, want)
			else
				Spring.SetConfigInt(s.key, want)
			end
			rescaled = rescaled or s.key == "ui_scale"
		end
	end
	return rescaled
end

-- This side's settings by the app's own names as the player has them now, looked at once a second. The engine drops a
-- setting from springsettings.cfg as soon as it has the engine's own value, the app fills the gap with the phone's at the
-- next start (SettingsMerge), and launch-bar.sh took that for the mouse's: from the second game on no edge scrolling, a
-- slow double click, no camera lock (dev phone, 2027-01-01).
local keptAs = {}
local function keepSettings()
	for _, s in ipairs(SETTINGS) do
		local key, now = (side == "mouse" and "BarDroidPc" or "BarDroidPhone") .. s.key, getSetting(s)
		if keptAs[key] ~= now then
			keptAs[key] = now
			Spring.SetConfigString(key, tostring(now))
		end
	end
end

-- All of it asked of BAR's handler at once: it queues the calls and does them in order as this frame's Update ends. Its
-- settings file is written once, after (finish): every one of the ~40 calls writes it whole.
local function change(to)
	local wh = handler()
	local t0 = Spring.GetTimer()
	remember(wh, side)
	local want = remembered(to)
	local function wanted(name, apps)
		local ki = wh.knownWidgets[name]
		if not ki or (apps and to == "mouse") then
			return false
		elseif to == "touch" and COPIES[name] and wanted(COPIES[name], true) then
			return false
		elseif want[name] then
			return want[name] > 0
		end
		return apps or ki.enabled == true -- (no word on it for that side: its default)
	end
	WG.BarDroidVanilla = to == "mouse" or nil -- (before the widgets start: they ask)
	local rescaled = swapSettings(to)
	pending = { to = to, t0 = t0, frame = Spring.GetDrawFrame(), save = rawget(wh, "SaveConfigData"), off = 0, on = 0 }
	wh.SaveConfigData = function() end

	-- (this widget itself never: it names ui_scale, so the reload below took it for one that reads the scale, and out it
	-- went in the middle of its own change: the new one began it again with the app's widgets already gone and wrote
	-- "none of them" down as the touch side, whose dock did not come back; dev phone, 2027-01-01)
	local toggled, on = { [widget:GetInfo().name] = true }, {}
	local first, second = { APPS, true }, { BARS, false }
	if to == "touch" then
		first, second = second, first
	end
	for _, list in ipairs({ first, second }) do
		for _, name in ipairs(list[1]) do
			toggled[name] = true
			local ki = wh.knownWidgets[name]
			if ki and ki.active and not wanted(name, list[2]) then
				wh:DisableWidget(name)
				pending.off = pending.off + 1
			elseif ki and not ki.active and wanted(name, list[2]) then
				on[#on + 1] = name
			end
		end
	end
	if rescaled and WG.BarDroidRescaleNames then -- (the rest of BAR's widgets that read the scale as they load)
		for _, name in ipairs(WG.BarDroidRescaleNames(toggled) or {}) do
			wh:DisableWidget(name)
			wh:EnableWidget(name)
		end
	end
	for _, name in ipairs(on) do
		if (want[name] or 0) > 0 then
			wh.orderList[name] = want[name]
		end
		wh:EnableWidget(name)
		pending.on = pending.on + 1
	end
	side = to
end

local function saveBack()
	local wh = widgetHandler
	if pending and pending.save then
		wh.SaveConfigData = pending.save -- luacheck: ignore 122
		pending.save = nil
	end
end

local function finish()
	local p = pending
	if Spring.GetDrawFrame() <= p.frame then
		return
	end
	saveBack()
	pending = nil
	local wh = widgetHandler
	local vsx, vsy = Spring.GetViewGeometry()
	pcall(wh.ViewResize, wh, vsx, vsy) -- (every panel lays itself out again: the scale, WG.BarDroidVanilla)
	pcall(wh.SaveConfigData, wh)
	Spring.SetConfigString("BarDroidUiMode", p.to)
	optionsFor = nil
	Spring.Echo(string.format("[bardroid-mode] %s: %d widgets out, %d in, %d ms ->",
		p.to == "mouse" and "mouse and keyboard, BAR's own interface" or "touch and gamepad, the app's interface", p.off, p.on,
		Spring.DiffTimers(Spring.GetTimer(), p.t0) * 1000)) -- (tools; "->": not shown by BAR's own chat)
end

-- "Mouse and keyboard only": under Control in the app's copy of BAR's settings (droidGroup, bardroid_options.lua), under
-- Custom in BAR's own, where BAR puts every option a widget adds
local function addOptions()
	local O = WG.options
	if not (O and O.addOptions) or optionsFor == O then
		return
	end
	optionsFor = O
	pcall(O.addOptions, { {
		id = "bardroid_mouse_only", droidGroup = "control", category = 1, type = "bool", value = only,
		name = "Mouse and keyboard only",
		description = "Touch and the gamepad are off for good and BAR is as on a PC. Off: whatever you use has the game",
		onchange = function(_, value)
			only = value and true or false
			writeWhole(CONTROLS, only and "only 1\n" or "only 0\n")
		end,
	} })
end

function widget:Initialize()
	local said = readLine(INPUT) or ""
	local input = said:match("^(%a+)") or "touch"
	only = said:find(" only", 1, true) ~= nil
	WG.BarDroidInput = input
	if input == "pad" then
		WG.BarDroidPadOnly = true -- (bardroid_touch.lua, "src pad")
	end
	side = Spring.GetConfigString("BarDroidUiMode", "touch") == "mouse" and "mouse" or "touch"
	WG.BarDroidVanilla = side == "mouse" or nil
	Spring.Echo("[bardroid-mode] controls " .. input .. (only and " only" or "") .. ", "
		.. (side == "mouse" and "BAR's own interface" or "the app's interface")
		.. (handler() and "" or "; no widget handler: this side for the whole game") .. " ->")
end

function widget:Shutdown()
	saveBack()
	WG.BarDroidVanilla = nil
	local O = WG.options
	if O and O.removeOption and optionsFor == O then
		pcall(O.removeOption, "bardroid_mouse_only")
	end
end

-- Back from the mouse the phone turns upright with the controls. The interface changes once it has: done before, it
-- was laid out for the sideways screen, its top bar twice as large over the minimap, and then once more seconds later
-- (dev phone, 2027-01-01). The app says when it turns ("turn", bardroid_touch.lua); 2 s at most.
local function turning()
	local at = WG.BarDroidTurnAt
	if not at then
		return false
	end
	local vsx, vsy = Spring.GetViewGeometry()
	if vsx > vsy and Spring.DiffTimers(Spring.GetTimer(), at) < 2 then
		return true
	end
	WG.BarDroidTurnAt = nil
	return false
end

local sinceOptions = 1
function widget:Update(dt)
	if pending then
		finish()
		return
	end
	local want = WG.BarDroidInput == "mouse" and "mouse" or "touch"
	if want ~= side and not failed and handler() and not (want == "touch" and turning()) then
		local ok, err = pcall(change, want)
		if not ok then
			failed = true
			saveBack()
			pending = nil
			Spring.Echo("[bardroid-mode] error, the interface stays as it is: " .. tostring(err))
		end
		return
	end
	sinceOptions = sinceOptions + dt
	if sinceOptions >= 1 then
		sinceOptions = 0
		addOptions()
		keepSettings()
	end
end
