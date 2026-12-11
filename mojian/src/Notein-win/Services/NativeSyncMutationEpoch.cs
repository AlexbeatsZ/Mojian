using System.Collections.Concurrent;
using System.IO;

namespace Notein_win.Services;

public sealed class NativeSyncMutationEpoch
{
    private static readonly ConcurrentDictionary<string, NativeSyncMutationEpoch> Workspaces = new(StringComparer.OrdinalIgnoreCase);
    private readonly object _gate = new();
    private readonly string _root;
    private long _epoch;
    private int _active;
    private bool _recoveryReloadPending;

    private NativeSyncMutationEpoch(string root) => _root = root;

    public static NativeSyncMutationEpoch ForRoot(string root) => Workspaces.GetOrAdd(
        Path.TrimEndingDirectorySeparator(Path.GetFullPath(root)), path => new NativeSyncMutationEpoch(path));

    public IDisposable BeginMutation()
    {
        lock (_gate)
        {
            _epoch++;
            _active++;
            return new Mutation(this);
        }
    }

    public long? Capture()
    {
        lock (_gate) return _active == 0 && !_recoveryReloadPending && !WorkspaceFolderMutation.RecoveryRequired(_root) ? _epoch : null;
    }

    public bool PublishIfUnchanged(long expected, Action publish)
    {
        lock (_gate)
        {
            if (_active != 0 || _epoch != expected || _recoveryReloadPending || WorkspaceFolderMutation.RecoveryRequired(_root)) return false;
            publish();
            return true;
        }
    }

    internal void SetRecoveryReloadPending(bool pending)
    {
        lock (_gate)
        {
            if (_recoveryReloadPending == pending) return;
            _recoveryReloadPending = pending;
            _epoch++;
        }
    }

    private sealed class Mutation(NativeSyncMutationEpoch owner) : IDisposable
    {
        private NativeSyncMutationEpoch? _owner = owner;

        public void Dispose()
        {
            var owner = Interlocked.Exchange(ref _owner, null);
            if (owner == null) return;
            lock (owner._gate)
            {
                owner._active--;
                owner._epoch++;
            }
        }
    }
}
