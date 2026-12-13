<!--
  DEPRECATED — this page is not mounted on any router and is no longer maintained; it will be
  removed in a future version. Do not import it from new code: the online API documentation is
  opened from the interface list (views/interface/list.vue, openOnlineApiDoc).
-->
<template>
  <div style="height:auto;">
    <iframe id="iframe"
            v-loading="loading"
            :src="url"
            width="100%"
            @load="resizeIframe"
            style="min-height:300px; width:100%;border:0;"
            frameborder="0"></iframe>
  </div>
</template>
 
<script>

/**
 * @deprecated Not routed and no longer maintained — this component will be removed in a future
 *   version. Do not import it from new code (see the notice at the top of this file).
 */
export default {
  name: 'SwaggerUI',
  data () {
    return {
      loading: false,
      url: ''
    }
  },
  methods: {
    resizeIframe: function (event) {
      // Size the iframe to fill the viewport
      var ifm = document.getElementById("iframe");
      ifm.height = document.documentElement.clientHeight;
      ifm.width = document.documentElement.clientWidth;

      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/node/gateway"
      }).then(
        res => {
          if (0 === res.data.code) {
            if (res.data.data && typeof res.data.data === 'string') {
              this.url = res.data.data + '/apidoc/index.html';
              console.log(this.url)
              // Hide loading effect once loaded
              this.loading = false;
            }
          } else {
            if (res.data.message) {
              alert(this.$t('common2.loadDataFailed') + res.data.message);
            }
          }
        }
      );
    }
  },
  mounted () {
    this.loading = true;
  },
}
</script>
 
<style>
/* Custom styles can be added here */
</style>