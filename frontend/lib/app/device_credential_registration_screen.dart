import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'app_providers.dart';

/// Screen for securely registering an administrator-issued device credential.
class DeviceCredentialRegistrationScreen extends ConsumerStatefulWidget {
  const DeviceCredentialRegistrationScreen({super.key, this.onRegistered});

  /// Called after the credential has been saved successfully.
  final VoidCallback? onRegistered;

  static const routeName = '/device-credential';

  @override
  ConsumerState<DeviceCredentialRegistrationScreen> createState() =>
      _DeviceCredentialRegistrationScreenState();
}

class _DeviceCredentialRegistrationScreenState
    extends ConsumerState<DeviceCredentialRegistrationScreen> {
  final _formKey = GlobalKey<FormState>();
  final _credentialController = TextEditingController();
  bool _isCredentialVisible = false;
  bool _isSaving = false;
  String? _statusMessage;
  bool _saveSucceeded = false;

  @override
  void dispose() {
    _credentialController.dispose();
    super.dispose();
  }

  Future<void> _saveCredential() async {
    if (_isSaving || !_formKey.currentState!.validate()) return;

    setState(() {
      _isSaving = true;
      _statusMessage = null;
    });

    try {
      await ref
          .read(credentialStoreProvider)
          .saveDeviceCredential(_credentialController.text);
      if (!mounted) return;
      _credentialController.clear();
      setState(() {
        _isSaving = false;
        _saveSucceeded = true;
        _statusMessage = '端末Credentialを安全に保存しました。';
      });
      widget.onRegistered?.call();
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _isSaving = false;
        _saveSucceeded = false;
        _statusMessage = '端末Credentialを保存できませんでした。もう一度お試しください。';
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('端末Credentialの登録')),
      body: SafeArea(
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 480),
            child: ListView(
              padding: const EdgeInsets.all(24),
              shrinkWrap: true,
              children: [
                const Text('管理者から発行された端末Credentialを入力してください。'),
                const SizedBox(height: 20),
                Form(
                  key: _formKey,
                  child: TextFormField(
                    controller: _credentialController,
                    obscureText: !_isCredentialVisible,
                    autocorrect: false,
                    enableSuggestions: false,
                    autofillHints: const [AutofillHints.password],
                    decoration: InputDecoration(
                      labelText: '端末Credential',
                      border: const OutlineInputBorder(),
                      suffixIcon: IconButton(
                        tooltip: _isCredentialVisible
                            ? 'Credentialを隠す'
                            : 'Credentialを表示',
                        onPressed: _isSaving
                            ? null
                            : () => setState(() {
                                _isCredentialVisible = !_isCredentialVisible;
                              }),
                        icon: Icon(
                          _isCredentialVisible
                              ? Icons.visibility_off
                              : Icons.visibility,
                        ),
                      ),
                    ),
                    validator: (value) => value == null || value.isEmpty
                        ? 'Credentialを入力してください。'
                        : null,
                    onChanged: (_) {
                      if (_statusMessage != null) {
                        setState(() {
                          _statusMessage = null;
                        });
                      }
                    },
                  ),
                ),
                const SizedBox(height: 16),
                FilledButton(
                  onPressed: _isSaving ? null : _saveCredential,
                  child: _isSaving
                      ? const SizedBox(
                          width: 20,
                          height: 20,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Text('安全に保存'),
                ),
                if (_statusMessage case final message?) ...[
                  const SizedBox(height: 16),
                  Text(
                    message,
                    key: const ValueKey('credential-registration-status'),
                    style: TextStyle(
                      color: _saveSucceeded
                          ? Theme.of(context).colorScheme.primary
                          : Theme.of(context).colorScheme.error,
                    ),
                  ),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }
}
