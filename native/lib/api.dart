import 'dart:convert';
import 'package:http/http.dart' as http;

class BridgeApi {
  static const String base = 'https://ino-production.up.railway.app';
  static const String _key = 'aljesi-9f3k2m8q';
  static const Duration _t = Duration(seconds: 8);

  static Future<Map<String, dynamic>> config(String device) async {
    final r = await http
        .get(Uri.parse('$base/v1/config?device=${Uri.encodeComponent(device)}'))
        .timeout(_t);
    if (r.statusCode != 200) throw Exception('http ${r.statusCode}');
    return jsonDecode(r.body) as Map<String, dynamic>;
  }

  static Future<bool> push(String device, Map<String, dynamic> values) async {
    final r = await http
        .post(
          Uri.parse('$base/v1/config/${Uri.encodeComponent(device)}'),
          headers: {'content-type': 'application/json', 'x-key': _key},
          body: jsonEncode(values),
        )
        .timeout(_t);
    return r.statusCode == 200;
  }
}
