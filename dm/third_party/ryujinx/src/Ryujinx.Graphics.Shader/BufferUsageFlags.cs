using System;

namespace Ryujinx.Graphics.Shader
{
    /// <summary>
    /// Flags that indicate how a buffer will be used in a shader.
    /// </summary>
    [Flags]
    public enum BufferUsageFlags : byte
    {
        None = 0,

        /// <summary>
        /// Buffer is written to.
        /// </summary>
        Write = 1 << 0,

        // nxnative: a storage buffer whose accesses are bounded by the host's length table (TranslationFlags.MetalStorageBounds)
        Bounded = 1 << 1,

        // Pocket Dock: a pushed address (c[24..31]) read at negative offsets: the shader's base is GlobalToStorage.PushBackMargin bytes before it (DMSH_VK_BF_BACK256)
        BackMargin = 1 << 2,
    }
}
