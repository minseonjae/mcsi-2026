// 서버 주소 클릭 시 복사
(function () {
  'use strict';
  document.querySelectorAll('.copy-address').forEach(function (btn) {
    btn.addEventListener('click', function () {
      if (!navigator.clipboard) return;
      navigator.clipboard.writeText(btn.dataset.copy).then(function () {
        btn.classList.add('copied');
        setTimeout(function () { btn.classList.remove('copied'); }, 1500);
      });
    });
  });
})();

// 표에서 서버 줄 아무 곳이나 누르면 상세 화면으로 (서버 이름 링크와 같은 주소).
// 키보드와 화면 낭독기는 줄 안의 서버 이름 링크를 쓴다
(function () {
  'use strict';
  document.querySelectorAll('tr[data-href]').forEach(function (row) {
    row.addEventListener('click', function (e) {
      if (e.target.closest('a, button') || (window.getSelection && String(window.getSelection()))) {
        return; // 링크를 직접 눌렀거나 글자를 고르는 중이면 그대로
      }
      if (e.ctrlKey || e.metaKey) {
        window.open(row.dataset.href, '_blank');
      } else {
        location.href = row.dataset.href;
      }
    });
  });
})();

// 공지 닫기 버튼 (Bootstrap 스크립트 없이 이것만 처리)
(function () {
  'use strict';
  document.querySelectorAll('[data-bs-dismiss="alert"]').forEach(function (btn) {
    btn.addEventListener('click', function () {
      var alert = btn.closest('.alert');
      if (alert) alert.remove();
    });
  });
})();
