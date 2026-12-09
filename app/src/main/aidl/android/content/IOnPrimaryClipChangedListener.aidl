// Mirrors the framework's hidden interface so the shell service can register a clipboard listener.
package android.content;
oneway interface IOnPrimaryClipChangedListener { void dispatchPrimaryClipChanged(); }
