#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shobjidl.h>
#include <shlwapi.h>
#include <new>
#include <string>
#include <vector>

#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "shlwapi.lib")
#pragma comment(lib, "user32.lib")

// {B7D8F140-6A12-4F53-9B9C-488210B90001}
static const CLSID CLSID_BrokenPhoneSendCommand =
    { 0xb7d8f140, 0x6a12, 0x4f53, { 0x9b, 0x9c, 0x48, 0x82, 0x10, 0xb9, 0x00, 0x01 } };

static HMODULE g_hModule = nullptr;
static LONG g_dllRefCount = 0;

static std::wstring GetBrokenPhoneExePath()
{
    wchar_t buf[MAX_PATH * 2] = {};
    DWORD len = GetModuleFileNameW(g_hModule, buf, _countof(buf));
    if (len == 0 || len >= _countof(buf)) return L"";
    PathRemoveFileSpecW(buf);
    std::wstring exe = std::wstring(buf) + L"\\BrokenPhone.exe";
    if (GetFileAttributesW(exe.c_str()) != INVALID_FILE_ATTRIBUTES)
        return exe;

    // Fallback to standard per-user install location
    wchar_t localApp[MAX_PATH] = {};
    if (GetEnvironmentVariableW(L"LOCALAPPDATA", localApp, _countof(localApp)) > 0)
    {
        std::wstring fallback = std::wstring(localApp) + L"\\Programs\\BrokenPhone\\BrokenPhone.exe";
        if (GetFileAttributesW(fallback.c_str()) != INVALID_FILE_ATTRIBUTES)
            return fallback;
    }
    return exe;
}

static bool TryForwardViaNamedPipe(const std::vector<std::wstring>& paths)
{
    HANDLE hPipe = CreateFileW(
        L"\\\\.\\pipe\\BrokenPhone_SendIpc_Pipe_v1",
        GENERIC_WRITE,
        0,
        nullptr,
        OPEN_EXISTING,
        0,
        nullptr);

    if (hPipe == INVALID_HANDLE_VALUE)
    {
        if (GetLastError() == ERROR_PIPE_BUSY && WaitNamedPipeW(L"\\\\.\\pipe\\BrokenPhone_SendIpc_Pipe_v1", 600))
        {
            hPipe = CreateFileW(
                L"\\\\.\\pipe\\BrokenPhone_SendIpc_Pipe_v1",
                GENERIC_WRITE,
                0,
                nullptr,
                OPEN_EXISTING,
                0,
                nullptr);
        }
    }
    if (hPipe == INVALID_HANDLE_VALUE) return false;

    std::string payload;
    for (const auto& wp : paths)
    {
        if (wp.empty()) continue;
        int utf8Len = WideCharToMultiByte(CP_UTF8, 0, wp.c_str(), (int)wp.size(), nullptr, 0, nullptr, nullptr);
        if (utf8Len <= 0) continue;
        std::string utf8(utf8Len, '\0');
        WideCharToMultiByte(CP_UTF8, 0, wp.c_str(), (int)wp.size(), &utf8[0], utf8Len, nullptr, nullptr);
        payload += utf8;
        payload += "\r\n";
    }

    DWORD written = 0;
    BOOL ok = payload.empty() ? FALSE : WriteFile(hPipe, payload.data(), (DWORD)payload.size(), &written, nullptr);
    FlushFileBuffers(hPipe);
    CloseHandle(hPipe);
    return ok && written == payload.size();
}

static void LaunchAppWithSendArgs(const std::vector<std::wstring>& paths)
{
    std::wstring exe = GetBrokenPhoneExePath();
    if (exe.empty()) return;

    std::wstring cmd = L"\"" + exe + L"\" --send";
    for (const auto& p : paths)
    {
        if (p.empty()) continue;
        std::wstring escaped = p;
        // Avoid trailing backslash escaping the closing quote in Windows argv parsing
        while (!escaped.empty() && escaped.back() == L'\\') escaped.pop_back();
        cmd += L" \"" + escaped + L"\"";
    }

    STARTUPINFOW si = {};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi = {};
    std::vector<wchar_t> mutableCmd(cmd.begin(), cmd.end());
    mutableCmd.push_back(L'\0');

    if (CreateProcessW(exe.c_str(), mutableCmd.data(), nullptr, nullptr, FALSE, 0, nullptr, nullptr, &si, &pi))
    {
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
    }
}

class BrokenPhoneExplorerCommand final : public IExplorerCommand
{
    LONG m_refCount = 1;

public:
    BrokenPhoneExplorerCommand() { InterlockedIncrement(&g_dllRefCount); }
    ~BrokenPhoneExplorerCommand() { InterlockedDecrement(&g_dllRefCount); }

    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_IExplorerCommand))
        {
            *ppv = static_cast<IExplorerCommand*>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }

    IFACEMETHODIMP_(ULONG) AddRef() override
    {
        return InterlockedIncrement(&m_refCount);
    }

    IFACEMETHODIMP_(ULONG) Release() override
    {
        LONG c = InterlockedDecrement(&m_refCount);
        if (c == 0) delete this;
        return c;
    }

    IFACEMETHODIMP GetTitle(IShellItemArray*, LPWSTR* ppszName) override
    {
        return SHStrDupW(L"Send to BrokenPhone", ppszName);
    }

    IFACEMETHODIMP GetIcon(IShellItemArray*, LPWSTR* ppszIcon) override
    {
        std::wstring exe = GetBrokenPhoneExePath();
        if (exe.empty()) return E_FAIL;
        std::wstring iconSpec = exe + L",0";
        return SHStrDupW(iconSpec.c_str(), ppszIcon);
    }

    IFACEMETHODIMP GetToolTip(IShellItemArray*, LPWSTR* ppszInfotip) override
    {
        return SHStrDupW(L"Send selected files wirelessly to your phone via BrokenPhone", ppszInfotip);
    }

    IFACEMETHODIMP GetCanonicalName(GUID* pguidCommandName) override
    {
        if (!pguidCommandName) return E_POINTER;
        *pguidCommandName = CLSID_BrokenPhoneSendCommand;
        return S_OK;
    }

    IFACEMETHODIMP GetState(IShellItemArray* psiItemArray, BOOL, EXPCMDSTATE* pCmdState) override
    {
        if (!pCmdState) return E_POINTER;
        DWORD count = 0;
        if (psiItemArray && SUCCEEDED(psiItemArray->GetCount(&count)) && count > 0)
        {
            *pCmdState = ECS_ENABLED;
        }
        else
        {
            *pCmdState = ECS_HIDDEN;
        }
        return S_OK;
    }

    IFACEMETHODIMP Invoke(IShellItemArray* psiItemArray, IBindCtx*) override
    {
        if (!psiItemArray) return S_OK;
        DWORD count = 0;
        if (FAILED(psiItemArray->GetCount(&count)) || count == 0) return S_OK;

        std::vector<std::wstring> paths;
        paths.reserve(count);
        for (DWORD i = 0; i < count; ++i)
        {
            IShellItem* item = nullptr;
            if (SUCCEEDED(psiItemArray->GetItemAt(i, &item)) && item)
            {
                PWSTR fsPath = nullptr;
                if (SUCCEEDED(item->GetDisplayName(SIGDN_FILESYSPATH, &fsPath)) && fsPath)
                {
                    paths.emplace_back(fsPath);
                    CoTaskMemFree(fsPath);
                }
                item->Release();
            }
        }

        if (!paths.empty())
        {
            if (!TryForwardViaNamedPipe(paths))
            {
                LaunchAppWithSendArgs(paths);
            }
        }
        return S_OK;
    }

    IFACEMETHODIMP GetFlags(EXPCMDFLAGS* pFlags) override
    {
        if (!pFlags) return E_POINTER;
        *pFlags = ECF_DEFAULT;
        return S_OK;
    }

    IFACEMETHODIMP EnumSubCommands(IEnumExplorerCommand** ppEnum) override
    {
        if (ppEnum) *ppEnum = nullptr;
        return E_NOTIMPL;
    }
};

class BrokenPhoneClassFactory final : public IClassFactory
{
    LONG m_refCount = 1;

public:
    BrokenPhoneClassFactory() { InterlockedIncrement(&g_dllRefCount); }
    ~BrokenPhoneClassFactory() { InterlockedDecrement(&g_dllRefCount); }

    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override
    {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_IClassFactory))
        {
            *ppv = static_cast<IClassFactory*>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }

    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&m_refCount); }
    IFACEMETHODIMP_(ULONG) Release() override
    {
        LONG c = InterlockedDecrement(&m_refCount);
        if (c == 0) delete this;
        return c;
    }

    IFACEMETHODIMP CreateInstance(IUnknown* pUnkOuter, REFIID riid, void** ppv) override
    {
        if (pUnkOuter) return CLASS_E_NOAGGREGATION;
        auto* cmd = new (std::nothrow) BrokenPhoneExplorerCommand();
        if (!cmd) return E_OUTOFMEMORY;
        HRESULT hr = cmd->QueryInterface(riid, ppv);
        cmd->Release();
        return hr;
    }

    IFACEMETHODIMP LockServer(BOOL fLock) override
    {
        if (fLock) InterlockedIncrement(&g_dllRefCount);
        else InterlockedDecrement(&g_dllRefCount);
        return S_OK;
    }
};

BOOL APIENTRY DllMain(HMODULE hModule, DWORD reason, LPVOID)
{
    if (reason == DLL_PROCESS_ATTACH)
    {
        g_hModule = hModule;
        DisableThreadLibraryCalls(hModule);
    }
    return TRUE;
}

STDAPI DllGetClassObject(REFCLSID rclsid, REFIID riid, LPVOID* ppv)
{
    if (!IsEqualCLSID(rclsid, CLSID_BrokenPhoneSendCommand))
        return CLASS_E_CLASSNOTAVAILABLE;

    auto* factory = new (std::nothrow) BrokenPhoneClassFactory();
    if (!factory) return E_OUTOFMEMORY;
    HRESULT hr = factory->QueryInterface(riid, ppv);
    factory->Release();
    return hr;
}

STDAPI DllCanUnloadNow()
{
    return g_dllRefCount == 0 ? S_OK : S_FALSE;
}
